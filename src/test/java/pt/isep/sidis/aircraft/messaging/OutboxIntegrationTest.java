package pt.isep.sidis.aircraft.messaging;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import pt.isep.sidis.aircraft.messaging.events.AircraftStatusChangedEvent;
import pt.isep.sidis.aircraft.messaging.outbox.OutboxDispatcher;
import pt.isep.sidis.aircraft.messaging.outbox.OutboxEvent;
import pt.isep.sidis.aircraft.messaging.outbox.OutboxEventRepository;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "aircraft.db.name=outbox_integration_test",
        "aircraft.bootstrap.enabled=false",
        "spring.rabbitmq.port=59999",
        "aisafe.outbox.interval-ms=600000",
        "spring.rabbitmq.template.observation-enabled=true"
})
public class OutboxIntegrationTest {

    @Autowired
    private DomainEventPublisher domainEventPublisher;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void rabbitTemplateHonorsSpringBootObservationProperty() {
        assertThat(ReflectionTestUtils.getField(rabbitTemplate, "observationEnabled")).isEqualTo(true);
    }

    @Test
    @Transactional
    void shouldEnqueueEventInOutboxTableWithW3CTraceparentOnPublish() {
        long countBefore = outboxEventRepository.count();
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String spanId = "00f067aa0ba902b7";

        MDC.put("traceId", traceId);
        MDC.put("spanId", spanId);
        try {
            AircraftStatusChangedEvent event = new AircraftStatusChangedEvent(
                    "CS-TPA", "AVAILABLE", "UNDER_MAINTENANCE", 1250.0
            );
            domainEventPublisher.publishAircraftStatusChanged(event);
        } finally {
            MDC.remove("traceId");
            MDC.remove("spanId");
        }

        List<OutboxEvent> all = outboxEventRepository.findAll();
        assertThat(all.size()).isGreaterThan((int) countBefore);

        OutboxEvent last = all.get(all.size() - 1);
        assertThat(last.getRoutingKey()).isEqualTo(RabbitMQConfig.ROUTING_KEY_AIRCRAFT_STATUS);
        assertThat(last.getPayload()).contains("CS-TPA");
        assertThat(last.getStatus()).isEqualTo("PENDING");
        assertThat(last.getTraceparent()).isEqualTo("00-" + traceId + "-" + spanId + "-01");
    }

    @Test
    void dispatcherPropagatesSavedTraceparentAndTracestateToAmqpMessage() {
        OutboxEventRepository mockRepo = mock(OutboxEventRepository.class);
        RabbitTemplate mockTemplate = mock(RabbitTemplate.class);
        RabbitOperations mockOps = mock(RabbitOperations.class);
        TransactionTemplate mockTx = mock(TransactionTemplate.class);

        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        String tracestate = "aisafe=t3";
        OutboxEvent event = new OutboxEvent(
                "evt-outbox-trace-1",
                "AircraftStatusChanged",
                RabbitMQConfig.ROUTING_KEY_AIRCRAFT_STATUS,
                "{\"registration\":\"CS-TPA\"}",
                traceparent,
                tracestate
        );

        when(mockRepo.findTop50ForUpdateSkipLocked("PENDING")).thenReturn(List.of(event));
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(mockTx).executeWithoutResult(any());
        when(mockTemplate.invoke(any())).thenAnswer(invocation -> {
            RabbitOperations.OperationsCallback<?> callback = invocation.getArgument(0);
            return callback.doInRabbit(mockOps);
        });

        OutboxDispatcher unitDispatcher = new OutboxDispatcher(
                mockRepo, mockTemplate, mockTx, RabbitMQConfig.EXCHANGE_NAME, 60000L);
        unitDispatcher.dispatchPending();

        ArgumentCaptor<Message> msgCaptor = ArgumentCaptor.forClass(Message.class);
        verify(mockOps).send(eq(RabbitMQConfig.EXCHANGE_NAME), eq(RabbitMQConfig.ROUTING_KEY_AIRCRAFT_STATUS), msgCaptor.capture());
        verify(mockOps).waitForConfirmsOrDie(5000);
        verify(mockRepo).delete(event);

        Message sent = msgCaptor.getValue();
        assertThat(sent.getMessageProperties().getHeaders().get("traceparent")).isEqualTo(traceparent);
        assertThat(sent.getMessageProperties().getHeaders().get("tracestate")).isEqualTo(tracestate);
        assertThat(sent.getMessageProperties().getMessageId()).isEqualTo("evt-outbox-trace-1");
    }

    @Test
    void concurrentReplicasSkipLockedPendingOutboxRows() throws Exception {
        outboxEventRepository.deleteAll();
        OutboxEvent saved = outboxEventRepository.saveAndFlush(new OutboxEvent(
                "evt-skip-locked-1",
                "AircraftStatusChanged",
                RabbitMQConfig.ROUTING_KEY_AIRCRAFT_STATUS,
                "{\"registration\":\"CS-TPA\"}"
        ));

        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<Integer> firstReplica = executor.submit(() -> transactionTemplate.execute(status -> {
                List<OutboxEvent> claimed = outboxEventRepository.findTop50ForUpdateSkipLocked("PENDING");
                firstLocked.countDown();
                try {
                    assertThat(releaseFirst.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return claimed.size();
            }));

            assertThat(firstLocked.await(5, TimeUnit.SECONDS)).isTrue();

            Integer secondReplicaCount = transactionTemplate.execute(status ->
                    outboxEventRepository.findTop50ForUpdateSkipLocked("PENDING").size()
            );
            assertThat(secondReplicaCount).isZero();

            releaseFirst.countDown();
            assertThat(firstReplica.get(5, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            outboxEventRepository.deleteById(saved.getId());
        }
    }

    @Test
    void shouldHandleDispatcherRunSafelyWhenBrokerOffline() {
        outboxDispatcher.dispatchPending();
        // Dispatches without throwing uncaught exceptions even when RabbitMQ broker is offline
    }
}
