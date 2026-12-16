package pt.isep.sidis.aircraft.readmodel;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import pt.isep.sidis.aircraft.eventsourcing.AircraftProjectionService;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;
import pt.isep.sidis.aircraft.repositories.MaintenanceRecordRepository;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Builds and periodically repairs the MongoDB CQRS Read Model from the PostgreSQL Event Store
 * and write-side maintenance records. Runs at startup (after Bootstrapper) and heals automatically
 * if MongoDB restarts or becomes temporarily unreachable.
 */
@Component
@ConditionalOnProperty(name = "aisafe.read-model.enabled", havingValue = "true")
@Order(Ordered.LOWEST_PRECEDENCE)
public class ReadModelSync implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ReadModelSync.class);

    private final AircraftReadModel readModel;
    private final AircraftProjectionService projectionService;
    private final MaintenanceRecordRepository maintenanceRecordRepository;
    private final TransactionTemplate transactionTemplate;
    private final long syncIntervalMs;
    private final long retryIntervalMs;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "aircraft-read-model-sync"));

    public ReadModelSync(AircraftReadModel readModel,
                         AircraftProjectionService projectionService,
                         MaintenanceRecordRepository maintenanceRecordRepository,
                         TransactionTemplate transactionTemplate,
                         @Value("${aisafe.read-model.sync-interval-ms:60000}") long syncIntervalMs,
                         @Value("${aisafe.read-model.retry-interval-ms:5000}") long retryIntervalMs) {
        this.readModel = readModel;
        this.projectionService = projectionService;
        this.maintenanceRecordRepository = maintenanceRecordRepository;
        this.transactionTemplate = transactionTemplate;
        this.syncIntervalMs = syncIntervalMs;
        this.retryIntervalMs = retryIntervalMs;
    }

    @Override
    public void run(ApplicationArguments args) {
        syncSafely();
        scheduler.scheduleWithFixedDelay(this::tick, retryIntervalMs, retryIntervalMs, TimeUnit.MILLISECONDS);
    }

    public SyncStats rebuildNow() {
        List<AircraftReadView> aircraftViews = projectionService.findAllReadViews();
        List<MaintenanceReadView> maintenanceViews = transactionTemplate.execute(status ->
                maintenanceRecordRepository.findAll().stream()
                        .map(MaintenanceReadView::from)
                        .toList());
        readModel.replaceAll(aircraftViews, maintenanceViews != null ? maintenanceViews : List.of());
        return new SyncStats(aircraftViews.size(), maintenanceViews != null ? maintenanceViews.size() : 0);
    }

    private void tick() {
        Instant last = readModel.lastSync();
        boolean due = last == null || last.plusMillis(syncIntervalMs).isBefore(Instant.now());
        if (!readModel.isReady() || due) {
            syncSafely();
        }
    }

    private void syncSafely() {
        try {
            rebuildNow();
        } catch (Exception e) {
            log.warn("Read model sync deferred (MongoDB unreachable): {}", e.getMessage());
        }
    }

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }

    public record SyncStats(int aircraftViews, int maintenanceViews) {}
}
