package pt.isep.sidis.aircraft.saga;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import pt.isep.sidis.aircraft.messaging.RabbitMQConfig;

import java.time.Instant;
import java.util.Locale;

/**
 * AMQP consumer for SFO Saga Step T3 commands (ReserveAircraft / ReleaseAircraft).
 * Ensures idempotent consumption, MDC sagaId correlation, Prometheus telemetry,
 * dead-letter rejection for poisoned messages, and publishes deterministic T3 replies.
 */
@Component
public class SfoSagaT3Listener {

    private static final Logger log = LoggerFactory.getLogger(SfoSagaT3Listener.class);
    private static final String STEP_T3 = "T3";

    private final AircraftReservationService reservationService;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;
    private final String exchangeName;
    private final String replyRoutingKey;

    public SfoSagaT3Listener(AircraftReservationService reservationService,
                             RabbitTemplate rabbitTemplate,
                             ObjectMapper objectMapper,
                             ObjectProvider<MeterRegistry> meterRegistryProvider,
                             @Value("${aisafe.rabbitmq.exchange:" + RabbitMQConfig.EXCHANGE_NAME + "}") String exchangeName,
                             @Value("${aisafe.saga.rabbitmq.reply-routing-key:" + RabbitMQConfig.ROUTING_KEY_SAGA_T3_REPLY + "}") String replyRoutingKey) {
        this.reservationService = reservationService;
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null;
        this.exchangeName = exchangeName;
        this.replyRoutingKey = replyRoutingKey;
    }

    @RabbitListener(
            queues = "${aisafe.saga.rabbitmq.command-queue:" + RabbitMQConfig.SAGA_T3_COMMAND_QUEUE + "}",
            autoStartup = "${aisafe.rabbitmq.listener.auto-startup:false}"
    )
    public void onAmqpMessage(Message message,
                              @Header(name = AmqpHeaders.RECEIVED_ROUTING_KEY, required = false) String routingKey) {
        SfoSagaT3Command command;
        try {
            command = objectMapper.readValue(message.getBody(), SfoSagaT3Command.class);
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            log.error("Rejecting poisoned SFO T3 command on routing key [{}] to DLQ: {}", routingKey, ex.getMessage());
            throw new AmqpRejectAndDontRequeueException("Invalid SFO T3 command payload", ex);
        } catch (Exception ex) {
            log.error("Failed reading SFO T3 command payload on routing key [{}]: {}", routingKey, ex.getMessage());
            throw new AmqpRejectAndDontRequeueException("Unreadable SFO T3 command payload", ex);
        }

        if ((command.eventId() == null || command.eventId().isBlank())
                && message.getMessageProperties() != null
                && message.getMessageProperties().getHeaders().containsKey("eventId")) {
            String headerEventId = String.valueOf(message.getMessageProperties().getHeaders().get("eventId"));
            command = new SfoSagaT3Command(
                    command.sagaId(),
                    headerEventId,
                    command.step(),
                    command.action(),
                    command.aircraftRegistration(),
                    command.flightNumber(),
                    command.departure(),
                    command.arrival(),
                    command.reason(),
                    command.requestedBy()
            );
        }

        if (command.sagaId() == null || command.sagaId().isBlank()
                || command.eventId() == null || command.eventId().isBlank()) {
            log.error("Rejecting SFO T3 command missing sagaId or eventId on routing key [{}] to DLQ", routingKey);
            throw new AmqpRejectAndDontRequeueException("SFO T3 command requires non-blank sagaId and eventId");
        }

        String incomingTraceparent = extractHeader(message, "traceparent");
        String incomingTracestate = extractHeader(message, "tracestate");

        SfoSagaT3Reply reply = processAndPublishReply(command, routingKey, incomingTraceparent, incomingTracestate);
        log.info("Published SFO T3 reply [{}] for saga {} aircraft {}", reply.result(), reply.sagaId(), reply.aircraftRegistration());
    }

    public SfoSagaT3Reply processAndPublishReply(SfoSagaT3Command command, String routingKey) {
        return processAndPublishReply(command, routingKey, null, null);
    }

    public SfoSagaT3Reply processAndPublishReply(SfoSagaT3Command command,
                                                 String routingKey,
                                                 String incomingTraceparent,
                                                 String incomingTracestate) {
        SfoSagaT3Reply reply = handleCommand(command, routingKey);
        rabbitTemplate.convertAndSend(exchangeName, replyRoutingKey, reply, msg -> {
            msg.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            if (reply.sagaId() != null) {
                msg.getMessageProperties().setCorrelationId(reply.sagaId());
                msg.getMessageProperties().setHeader("sagaId", reply.sagaId());
            }
            if (reply.eventId() != null) {
                msg.getMessageProperties().setMessageId(reply.eventId());
                msg.getMessageProperties().setHeader("eventId", reply.eventId());
            }
            msg.getMessageProperties().setHeader("step", STEP_T3);
            if (incomingTraceparent != null && !incomingTraceparent.isBlank()
                    && !msg.getMessageProperties().getHeaders().containsKey("traceparent")) {
                msg.getMessageProperties().setHeader("traceparent", incomingTraceparent);
            }
            if (incomingTracestate != null && !incomingTracestate.isBlank()
                    && !msg.getMessageProperties().getHeaders().containsKey("tracestate")) {
                msg.getMessageProperties().setHeader("tracestate", incomingTracestate);
            }
            msg.getMessageProperties().getHeaders().remove("__TypeId__");
            return msg;
        });
        return reply;
    }

    private String extractHeader(Message message, String headerName) {
        if (message == null || message.getMessageProperties() == null) {
            return null;
        }
        Object value = message.getMessageProperties().getHeaders().get(headerName);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    public SfoSagaT3Reply handleCommand(SfoSagaT3Command command, String routingKey) {
        if (command == null) {
            throw new AmqpRejectAndDontRequeueException("Null SFO T3 command");
        }

        boolean compensate = command.isCompensation()
                || (routingKey != null && routingKey.toLowerCase(Locale.ROOT).endsWith(".compensate"));

        String effectiveEventId = resolveEffectiveEventId(command, compensate);
        String previousSagaId = MDC.get("sagaId");
        Timer.Sample sample = meterRegistry != null ? Timer.start(meterRegistry) : null;

        if (command.sagaId() != null && !command.sagaId().isBlank()) {
            MDC.put("sagaId", command.sagaId());
        }

        try {
            AircraftReservationService.ReservationDecision decision = compensate
                    ? reservationService.releaseReservation(
                            command.sagaId(),
                            effectiveEventId,
                            command.aircraftRegistration(),
                            command.reason(),
                            command.requestedBy())
                    : reservationService.reserveAircraft(
                            command.sagaId(),
                            effectiveEventId,
                            command.aircraftRegistration(),
                            command.flightNumber(),
                            command.departure(),
                            command.arrival(),
                            command.requestedBy());

            SfoSagaT3Reply reply = new SfoSagaT3Reply(
                    decision.sagaId(),
                    effectiveEventId,
                    STEP_T3,
                    decision.aircraftRegistration(),
                    decision.status().name(),
                    decision.reason(),
                    Instant.now()
            );

            recordMetrics(sample, compensate ? "release" : "reserve", decision.status().name().toLowerCase(Locale.ROOT));
            return reply;
        } finally {
            if (previousSagaId != null) {
                MDC.put("sagaId", previousSagaId);
            } else {
                MDC.remove("sagaId");
            }
        }
    }

    private String resolveEffectiveEventId(SfoSagaT3Command command, boolean compensate) {
        if (command.eventId() != null && !command.eventId().isBlank()) {
            return command.eventId();
        }
        if (command.sagaId() != null && !command.sagaId().isBlank()) {
            return command.sagaId() + ":" + (compensate ? "release" : "reserve");
        }
        return null;
    }

    private void recordMetrics(Timer.Sample sample, String operation, String result) {
        if (meterRegistry == null) {
            return;
        }
        meterRegistry.counter("aisafe_saga_t3_commands_total", "operation", operation, "result", result).increment();
        if (sample != null) {
            sample.stop(meterRegistry.timer("aisafe_saga_t3_duration_seconds", "operation", operation, "result", result));
        }
    }
}
