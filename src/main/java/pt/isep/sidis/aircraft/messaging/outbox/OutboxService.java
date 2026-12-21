package pt.isep.sidis.aircraft.messaging.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Service to enqueue domain events into the transactional outbox table.
 * Saved within the business transaction, ensuring zero phantom events on rollback,
 * and capturing W3C Trace Context (traceparent/tracestate) for distributed tracing.
 */
@Service
public class OutboxService {

    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);
    private static final Pattern HEX_32 = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final Pattern HEX_16 = Pattern.compile("^[0-9a-fA-F]{16}$");

    private final OutboxEventRepository outboxRepository;
    private final OutboxDispatcher dispatcher;
    private final ObjectMapper objectMapper;

    public OutboxService(OutboxEventRepository outboxRepository,
                         OutboxDispatcher dispatcher,
                         ObjectMapper objectMapper) {
        this.outboxRepository = outboxRepository;
        this.dispatcher = dispatcher;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void enqueue(String routingKey, String eventId, String eventType, Object event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            String traceparent = currentTraceparent();
            String tracestate = currentTracestate();
            OutboxEvent outboxEvent = new OutboxEvent(eventId, eventType, routingKey, payload, traceparent, tracestate);
            outboxRepository.save(outboxEvent);

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        dispatcher.wakeUp();
                    }
                });
            } else {
                dispatcher.wakeUp();
            }
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize event [{}] to JSON for outbox: {}", eventId, e.getMessage());
            throw new RuntimeException("Outbox serialization error", e);
        }
    }

    private String currentTraceparent() {
        SpanContext ctx = Span.current().getSpanContext();
        if (ctx != null && ctx.isValid()) {
            return "00-" + ctx.getTraceId() + "-" + ctx.getSpanId() + "-" + ctx.getTraceFlags().asHex();
        }
        String traceId = MDC.get("traceId");
        String spanId = MDC.get("spanId");
        if (traceId != null && spanId != null
                && HEX_32.matcher(traceId).matches()
                && HEX_16.matcher(spanId).matches()) {
            return "00-" + traceId.toLowerCase() + "-" + spanId.toLowerCase() + "-01";
        }
        return null;
    }

    private String currentTracestate() {
        SpanContext ctx = Span.current().getSpanContext();
        if (ctx == null || !ctx.isValid()) {
            return null;
        }
        Map<String, String> entries = ctx.getTraceState().asMap();
        if (entries.isEmpty()) {
            return null;
        }
        return entries.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(","));
    }
}
