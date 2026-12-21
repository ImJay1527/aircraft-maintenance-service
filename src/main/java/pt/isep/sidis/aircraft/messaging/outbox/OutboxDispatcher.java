package pt.isep.sidis.aircraft.messaging.outbox;

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import pt.isep.sidis.aircraft.messaging.RabbitMQConfig;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dispatches pending outbox events asynchronously to RabbitMQ broker.
 * Implements resilient retry with at-least-once delivery guarantee, publisher confirms,
 * W3C Trace Context (traceparent) propagation across the outbox boundary,
 * and confirmed event deletion.
 */
@Component
public class OutboxDispatcher {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);

    private static final TextMapGetter<Map<String, String>> MAP_GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier != null ? carrier.get(key) : null;
        }
    };

    private final OutboxEventRepository outboxRepository;
    private final RabbitTemplate rabbitTemplate;
    private final TransactionTemplate transactionTemplate;
    private final String exchangeName;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "outbox-dispatcher"));
    private final AtomicBoolean wakeUpQueued = new AtomicBoolean(false);

    public OutboxDispatcher(OutboxEventRepository outboxRepository,
                            RabbitTemplate rabbitTemplate,
                            TransactionTemplate transactionTemplate,
                            @Value("${aisafe.rabbitmq.exchange:" + RabbitMQConfig.EXCHANGE_NAME + "}") String exchangeName,
                            @Value("${aisafe.outbox.interval-ms:1000}") long intervalMs) {
        this.outboxRepository = outboxRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.transactionTemplate = transactionTemplate;
        this.exchangeName = exchangeName;
        executor.scheduleWithFixedDelay(this::dispatchPendingSafely, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    public void wakeUp() {
        if (wakeUpQueued.compareAndSet(false, true)) {
            executor.execute(() -> {
                wakeUpQueued.set(false);
                dispatchPendingSafely();
            });
        }
    }

    private void dispatchPendingSafely() {
        try {
            dispatchPending();
        } catch (Exception e) {
            log.warn("Outbox dispatch run failed: {}", e.getMessage());
        }
    }

    public synchronized void dispatchPending() {
        transactionTemplate.executeWithoutResult(status -> {
            List<OutboxEvent> pending = outboxRepository.findTop50ByStatusOrderByIdAsc("PENDING");
            if (pending.isEmpty()) {
                return;
            }

            for (OutboxEvent event : pending) {
                String previousTraceId = MDC.get("traceId");
                String previousSpanId = MDC.get("spanId");
                applyTraceMdc(event.getTraceparent());
                try {
                    Message message = MessageBuilder.withBody(event.getPayload().getBytes(StandardCharsets.UTF_8))
                            .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                            .setContentEncoding(StandardCharsets.UTF_8.name())
                            .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                            .setMessageId(event.getEventId())
                            .setHeader("eventId", event.getEventId())
                            .setHeader("eventType", event.getEventType())
                            .build();
                    if (event.getTraceparent() != null && !event.getTraceparent().isBlank()) {
                        message.getMessageProperties().setHeader("traceparent", event.getTraceparent());
                    }
                    if (event.getTracestate() != null && !event.getTracestate().isBlank()) {
                        message.getMessageProperties().setHeader("tracestate", event.getTracestate());
                    }

                    Context parentContext = extractTraceContext(event.getTraceparent(), event.getTracestate());
                    try (Scope ignored = parentContext.makeCurrent()) {
                        rabbitTemplate.invoke(operations -> {
                            operations.send(exchangeName, event.getRoutingKey(), message);
                            operations.waitForConfirmsOrDie(5000);
                            return null;
                        });
                    }

                    // Publisher confirm verified: delete row to prevent unbounded table growth
                    outboxRepository.delete(event);
                    log.info("Outbox published and confirmed event [{}] ({}) to exchange [{}] with routing key [{}]",
                            event.getEventId(), event.getEventType(), exchangeName, event.getRoutingKey());
                } catch (Exception e) {
                    event.incrementRetry();
                    outboxRepository.save(event);
                    log.warn("Failed to publish outbox event [{}] to RabbitMQ: {}. Broker offline; will retry.",
                            event.getEventId(), e.getMessage());
                    break; // stop current batch if broker unreachable
                } finally {
                    restoreMdc("traceId", previousTraceId);
                    restoreMdc("spanId", previousSpanId);
                }
            }
        });
    }

    private Context extractTraceContext(String traceparent, String tracestate) {
        if (traceparent == null || traceparent.isBlank()) {
            return Context.current();
        }
        Map<String, String> carrier = new HashMap<>();
        carrier.put("traceparent", traceparent);
        if (tracestate != null && !tracestate.isBlank()) {
            carrier.put("tracestate", tracestate);
        }
        return W3CTraceContextPropagator.getInstance().extract(Context.root(), carrier, MAP_GETTER);
    }

    private void applyTraceMdc(String traceparent) {
        if (traceparent == null || traceparent.isBlank()) {
            return;
        }
        String[] parts = traceparent.split("-");
        if (parts.length == 4 && parts[1].length() == 32 && parts[2].length() == 16) {
            MDC.put("traceId", parts[1]);
            MDC.put("spanId", parts[2]);
        }
    }

    private void restoreMdc(String key, String previousValue) {
        if (previousValue != null) {
            MDC.put(key, previousValue);
        } else {
            MDC.remove(key);
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
