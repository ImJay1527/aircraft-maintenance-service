package pt.isep.sidis.aircraft.saga;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import pt.isep.sidis.aircraft.cqrs.commands.RegisterAircraftCommand;
import pt.isep.sidis.aircraft.cqrs.handlers.AircraftCommandHandler;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventStore;
import pt.isep.sidis.aircraft.messaging.RabbitMQConfig;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Tests the SFO Step T3 AMQP listener: reservation, 38-min rejection,
 * idempotent duplicate redeliveries, ReleaseAircraft compensation, DLQ rejection,
 * and Prometheus counters.
 */
@SpringBootTest(properties = {"aircraft.db.name=sfo_t3_listener_test", "aircraft.bootstrap.enabled=true"})
class SfoSagaT3ListenerTest {

    @Autowired
    private AircraftReservationService reservationService;

    @Autowired
    private AircraftCommandHandler aircraftCommandHandler;

    @Autowired
    private AircraftEventStore eventStore;

    @Autowired
    private ObjectMapper objectMapper;

    private SfoSagaT3Listener buildListener(RabbitTemplate mockTemplate, SimpleMeterRegistry metrics) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        factory.addBean("meterRegistry", metrics);
        return new SfoSagaT3Listener(
                reservationService,
                mockTemplate,
                objectMapper,
                factory.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class),
                RabbitMQConfig.EXCHANGE_NAME,
                RabbitMQConfig.ROUTING_KEY_SAGA_T3_REPLY
        );
    }

    @Test
    void reserveTurnaroundRejectAndCompensateOverAmqpWithIdempotency() {
        String reg = "CS-AMQP1";
        aircraftCommandHandler.handle(new RegisterAircraftCommand(reg, "SN-AMQP-1", "A320neo"));

        RabbitTemplate mockTemplate = mock(RabbitTemplate.class);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        SfoSagaT3Listener listener = buildListener(mockTemplate, metrics);

        String reserveJson = """
                {
                  "sagaId": "saga-amqp-1",
                  "eventId": "evt-amqp-1",
                  "step": "T3",
                  "action": "ReserveAircraft",
                  "aircraftRegistration": "CS-AMQP1",
                  "flightNumber": "TP701",
                  "departure": "2026-12-22T10:00:00Z",
                  "arrival": "2026-12-22T12:00:00Z"
                }
                """;
        Message reserveMsg = new Message(reserveJson.getBytes(StandardCharsets.UTF_8), new MessageProperties());

        // Deliver twice (at-least-once duplicate redelivery)
        listener.onAmqpMessage(reserveMsg, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);
        listener.onAmqpMessage(reserveMsg, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);

        ArgumentCaptor<Object> replyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(mockTemplate, times(2)).convertAndSend(
                eq(RabbitMQConfig.EXCHANGE_NAME),
                eq(RabbitMQConfig.ROUTING_KEY_SAGA_T3_REPLY),
                replyCaptor.capture(),
                any(MessagePostProcessor.class)
        );

        SfoSagaT3Reply firstReply = (SfoSagaT3Reply) replyCaptor.getAllValues().get(0);
        SfoSagaT3Reply secondReply = (SfoSagaT3Reply) replyCaptor.getAllValues().get(1);
        assertThat(firstReply.result()).isEqualTo("RESERVED");
        assertThat(secondReply.result()).isEqualTo("RESERVED");
        assertThat(eventStore.loadState(reg).getActiveReservations()).hasSize(1);

        // Turnaround conflict (< 38 min) also remains REJECTED on duplicate delivery
        String conflictJson = """
                {
                  "sagaId": "saga-amqp-2",
                  "eventId": "evt-amqp-2",
                  "step": "T3",
                  "aircraftRegistration": "CS-AMQP1",
                  "departure": "2026-12-22T12:20:00Z",
                  "arrival": "2026-12-22T14:00:00Z"
                }
                """;
        Message conflictMsg = new Message(conflictJson.getBytes(StandardCharsets.UTF_8), new MessageProperties());
        listener.onAmqpMessage(conflictMsg, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);
        listener.onAmqpMessage(conflictMsg, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);

        verify(mockTemplate, times(4)).convertAndSend(
                eq(RabbitMQConfig.EXCHANGE_NAME),
                eq(RabbitMQConfig.ROUTING_KEY_SAGA_T3_REPLY),
                replyCaptor.capture(),
                any(MessagePostProcessor.class)
        );
        assertThat(((SfoSagaT3Reply) replyCaptor.getAllValues().get(4)).result()).isEqualTo("REJECTED");
        assertThat(((SfoSagaT3Reply) replyCaptor.getAllValues().get(5)).result()).isEqualTo("REJECTED");

        // Compensate (ReleaseAircraft)
        String compensateJson = """
                {
                  "sagaId": "saga-amqp-1",
                  "eventId": "evt-amqp-comp-1",
                  "step": "T3",
                  "action": "ReleaseAircraft",
                  "aircraftRegistration": "CS-AMQP1",
                  "reason": "T2 runway too short (R2)"
                }
                """;
        listener.onAmqpMessage(
                new Message(compensateJson.getBytes(StandardCharsets.UTF_8), new MessageProperties()),
                RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMPENSATE
        );

        assertThat(eventStore.loadState(reg).getActiveReservations()).isEmpty();
        assertThat(metrics.counter("aisafe_saga_t3_commands_total", "operation", "reserve", "result", "reserved").count())
                .isEqualTo(2.0);
        assertThat(metrics.counter("aisafe_saga_t3_commands_total", "operation", "reserve", "result", "rejected").count())
                .isEqualTo(2.0);
        assertThat(metrics.counter("aisafe_saga_t3_commands_total", "operation", "release", "result", "released").count())
                .isEqualTo(1.0);
    }

    @Test
    void poisonedPayloadThrowsAmqpRejectAndDontRequeueForDlqRouting() {
        RabbitTemplate mockTemplate = mock(RabbitTemplate.class);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        SfoSagaT3Listener listener = buildListener(mockTemplate, metrics);

        Message badMessage = new Message("{not-valid-json".getBytes(StandardCharsets.UTF_8), new MessageProperties());
        assertThatThrownBy(() -> listener.onAmqpMessage(badMessage, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);

        String missingEventId = """
                {
                  "sagaId": "saga-missing-evt",
                  "step": "T3",
                  "action": "ReserveAircraft",
                  "aircraftRegistration": "CS-TPA"
                }
                """;
        Message incompleteMsg = new Message(missingEventId.getBytes(StandardCharsets.UTF_8), new MessageProperties());
        assertThatThrownBy(() -> listener.onAmqpMessage(incompleteMsg, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }

    @Test
    void replyPostProcessorStripsTypeIdAndSetsPersistentMessageId() throws Exception {
        RabbitTemplate mockTemplate = mock(RabbitTemplate.class);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        SfoSagaT3Listener listener = buildListener(mockTemplate, metrics);

        SfoSagaT3Command cmd = new SfoSagaT3Command(
                "saga-hdr-1",
                "evt-hdr-1",
                "T3",
                "ReserveAircraft",
                "CS-TPA",
                "TP777",
                java.time.Instant.parse("2026-12-23T10:00:00Z"),
                java.time.Instant.parse("2026-12-23T12:00:00Z"),
                null
        );
        listener.processAndPublishReply(cmd, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);

        ArgumentCaptor<MessagePostProcessor> mppCaptor = ArgumentCaptor.forClass(MessagePostProcessor.class);
        ArgumentCaptor<Object> replyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(mockTemplate).convertAndSend(
                eq(RabbitMQConfig.EXCHANGE_NAME),
                eq(RabbitMQConfig.ROUTING_KEY_SAGA_T3_REPLY),
                replyCaptor.capture(),
                mppCaptor.capture()
        );

        Message simulatedConverted = new org.springframework.amqp.support.converter.Jackson2JsonMessageConverter(objectMapper)
                .toMessage(replyCaptor.getValue(), new MessageProperties());
        assertThat(simulatedConverted.getMessageProperties().getHeaders()).containsKey("__TypeId__");

        Message processed = mppCaptor.getValue().postProcessMessage(simulatedConverted);
        assertThat(processed.getMessageProperties().getHeaders()).doesNotContainKey("__TypeId__");
        assertThat(processed.getMessageProperties().getMessageId()).isEqualTo("evt-hdr-1");
        assertThat(processed.getMessageProperties().getCorrelationId()).isEqualTo("saga-hdr-1");
        assertThat(processed.getMessageProperties().getDeliveryMode())
                .isEqualTo(org.springframework.amqp.core.MessageDeliveryMode.PERSISTENT);
    }

    @Test
    void incomingTraceparentAndTracestatePropagateToReplyHeaders() throws Exception {
        RabbitTemplate mockTemplate = mock(RabbitTemplate.class);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        SfoSagaT3Listener listener = buildListener(mockTemplate, metrics);

        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        String tracestate = "vendor=aisafe";

        String reserveJson = """
                {
                  "sagaId": "saga-trace-1",
                  "eventId": "evt-trace-1",
                  "step": "T3",
                  "action": "ReserveAircraft",
                  "aircraftRegistration": "CS-TPA",
                  "flightNumber": "TP888",
                  "departure": "2026-12-24T10:00:00Z",
                  "arrival": "2026-12-24T12:00:00Z"
                }
                """;
        MessageProperties props = new MessageProperties();
        props.setHeader("traceparent", traceparent);
        props.setHeader("tracestate", tracestate);
        Message incoming = new Message(reserveJson.getBytes(StandardCharsets.UTF_8), props);

        listener.onAmqpMessage(incoming, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);

        ArgumentCaptor<MessagePostProcessor> mppCaptor = ArgumentCaptor.forClass(MessagePostProcessor.class);
        ArgumentCaptor<Object> replyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(mockTemplate).convertAndSend(
                eq(RabbitMQConfig.EXCHANGE_NAME),
                eq(RabbitMQConfig.ROUTING_KEY_SAGA_T3_REPLY),
                replyCaptor.capture(),
                mppCaptor.capture()
        );

        Message simulatedConverted = new org.springframework.amqp.support.converter.Jackson2JsonMessageConverter(objectMapper)
                .toMessage(replyCaptor.getValue(), new MessageProperties());
        Message processed = mppCaptor.getValue().postProcessMessage(simulatedConverted);

        assertThat(processed.getMessageProperties().getHeaders().get("traceparent")).isEqualTo(traceparent);
        assertThat(processed.getMessageProperties().getHeaders().get("tracestate")).isEqualTo(tracestate);
    }

    @Test
    void requestedByActorIsRecordedAsEventStoreCausedByOnReserveAndRelease() {
        String reg = "CS-ACTOR1";
        aircraftCommandHandler.handle(new RegisterAircraftCommand(reg, "SN-ACTOR-1", "A320neo"));

        RabbitTemplate mockTemplate = mock(RabbitTemplate.class);
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        SfoSagaT3Listener listener = buildListener(mockTemplate, metrics);

        String reserveJson = """
                {
                  "sagaId": "saga-actor-1",
                  "eventId": "evt-actor-res-1",
                  "step": "T3",
                  "action": "ReserveAircraft",
                  "requestedBy": "planner.user",
                  "aircraftRegistration": "CS-ACTOR1",
                  "flightNumber": "TP950",
                  "departure": "2026-12-25T10:00:00Z",
                  "arrival": "2026-12-25T12:00:00Z"
                }
                """;
        listener.onAmqpMessage(
                new Message(reserveJson.getBytes(StandardCharsets.UTF_8), new MessageProperties()),
                RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND
        );

        var eventsAfterReserve = eventStore.listEvents(reg);
        assertThat(eventsAfterReserve.get(eventsAfterReserve.size() - 1).getCausedBy()).isEqualTo("planner.user");

        String releaseJson = """
                {
                  "sagaId": "saga-actor-1",
                  "eventId": "evt-actor-rel-1",
                  "step": "T3",
                  "action": "ReleaseAircraft",
                  "requestedBy": "admin.user",
                  "aircraftRegistration": "CS-ACTOR1",
                  "reason": "Scheduled flight cancelled"
                }
                """;
        listener.onAmqpMessage(
                new Message(releaseJson.getBytes(StandardCharsets.UTF_8), new MessageProperties()),
                RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMPENSATE
        );

        var eventsAfterRelease = eventStore.listEvents(reg);
        assertThat(eventsAfterRelease.get(eventsAfterRelease.size() - 1).getCausedBy()).isEqualTo("admin.user");
    }
}
