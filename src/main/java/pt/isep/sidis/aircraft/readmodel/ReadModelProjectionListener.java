package pt.isep.sidis.aircraft.readmodel;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Projects committed write-side changes into the dedicated CQRS read model asynchronously
 * after the PostgreSQL transaction commits.
 *
 * Running projections on a dedicated bounded executor keeps write-side HTTP requests and
 * SFO Saga Step T3 AMQP replies completely decoupled from MongoDB latency or outages;
 * any failed or dropped projection is reconciled automatically by {@link ReadModelSync}.
 */
@Component
public class ReadModelProjectionListener {

    private static final Logger log = LoggerFactory.getLogger(ReadModelProjectionListener.class);
    private static final int MAX_PENDING_PROJECTIONS = 512;

    private final AircraftReadModel readModel;
    private final ExecutorService executor;

    public ReadModelProjectionListener(AircraftReadModel readModel) {
        this.readModel = readModel;
        AtomicInteger threadIndex = new AtomicInteger(1);
        this.executor = new ThreadPoolExecutor(
                2,
                2,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(MAX_PENDING_PROJECTIONS),
                r -> {
                    Thread t = new Thread(r, "read-model-projector-" + threadIndex.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    public record AircraftProjectedEvent(AircraftReadView view) {}

    public record MaintenanceProjectedEvent(MaintenanceReadView view) {}

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAircraftProjected(AircraftProjectedEvent event) {
        if (event == null || event.view() == null || readModel.state() == ReadModelState.DISABLED) {
            return;
        }
        submitAsync("aircraft:" + event.view().getRegistrationNumber(),
                () -> readModel.projectAircraft(event.view()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMaintenanceProjected(MaintenanceProjectedEvent event) {
        if (event == null || event.view() == null || readModel.state() == ReadModelState.DISABLED) {
            return;
        }
        submitAsync("maintenance:" + event.view().getId(),
                () -> readModel.projectMaintenance(event.view()));
    }

    private void submitAsync(String target, Runnable task) {
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } catch (Exception ex) {
                    log.warn("Async CQRS projection failed for {} (ReadModelSync will reconcile): {}",
                            target, ex.getMessage());
                }
            });
        } catch (RejectedExecutionException ex) {
            log.warn("Async CQRS projection queue full for {}; dropping and deferring to ReadModelSync", target);
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
