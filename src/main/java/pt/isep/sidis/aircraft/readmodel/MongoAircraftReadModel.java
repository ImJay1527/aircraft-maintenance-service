package pt.isep.sidis.aircraft.readmodel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;
import pt.isep.sidis.aircraft.api.dto.MaintenanceCostSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceHoursSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceTurnaroundSummaryDTO;
import pt.isep.sidis.aircraft.domain.MaintenanceStatus;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/**
 * Polyglot CQRS Read Model backed by MongoDB (physically separate from the PostgreSQL write/event-store database).
 * Maintains four collections tailored to the service's query patterns:
 * <ul>
 *     <li>{@code aircraft_views} — denormalized aircraft projections fed by the Event Store &amp; domain events</li>
 *     <li>{@code maintenance_views} — denormalized maintenance records (aircraft + model + template flattened)</li>
 *     <li>{@code aircraft_maintenance_stats} — precomputed per-aircraft maintenance hours &amp; costs</li>
 *     <li>{@code model_maintenance_stats} — precomputed per-model costs &amp; average turnaround times</li>
 * </ul>
 * If MongoDB becomes unavailable, state transitions to {@link ReadModelState#STALE} and reads throw
 * {@link ReadModelUnavailableException} so the query layer falls back transparently to PostgreSQL.
 */
@Component
@ConditionalOnProperty(name = "aisafe.read-model.enabled", havingValue = "true")
public class MongoAircraftReadModel implements AircraftReadModel {

    public static final String AIRCRAFT_COLLECTION = "aircraft_views";
    public static final String MAINTENANCE_COLLECTION = "maintenance_views";
    public static final String AIRCRAFT_STATS_COLLECTION = "aircraft_maintenance_stats";
    public static final String MODEL_STATS_COLLECTION = "model_maintenance_stats";

    private static final Logger log = LoggerFactory.getLogger(MongoAircraftReadModel.class);

    private final MongoTemplate mongo;
    private final Object writeLock = new Object();
    private final AtomicReference<ReadModelState> currentState = new AtomicReference<>(ReadModelState.BUILDING);
    private final AtomicReference<Instant> lastSyncAt = new AtomicReference<>();

    public MongoAircraftReadModel(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public ReadModelState state() {
        return currentState.get();
    }

    @Override
    public Instant lastSync() {
        return lastSyncAt.get();
    }

    @Override
    public void markStale() {
        currentState.set(ReadModelState.STALE);
    }

    @Override
    public void projectAircraft(AircraftReadView view) {
        if (view == null || view.getRegistrationNumber() == null) {
            return;
        }
        synchronized (writeLock) {
            try {
                String reg = view.getRegistrationNumber().toUpperCase();
                AircraftDocument existing = mongo.findById(reg, AircraftDocument.class, AIRCRAFT_COLLECTION);
                if (existing != null && existing.getStreamVersion() > view.getStreamVersion()) {
                    return; // ignore stale or out-of-order projection
                }
                AircraftDocument doc = AircraftDocument.from(view);
                doc.setRegistrationNumber(reg);
                mongo.save(doc, AIRCRAFT_COLLECTION);
            } catch (DataAccessException e) {
                log.warn("MongoDB read model unavailable while projecting aircraft {}: {}",
                        view.getRegistrationNumber(), e.getMessage());
                currentState.set(ReadModelState.STALE);
            }
        }
    }

    @Override
    public void projectMaintenance(MaintenanceReadView view) {
        if (view == null || view.getId() == null) {
            return;
        }
        synchronized (writeLock) {
            try {
                MaintenanceDocument existing = mongo.findById(view.getId(), MaintenanceDocument.class, MAINTENANCE_COLLECTION);
                long incomingVersion = view.getVersion() != null ? view.getVersion() : 0L;
                if (existing != null && existing.getVersion() != null && existing.getVersion() > incomingVersion) {
                    return; // ignore stale or duplicate projection
                }
                MaintenanceDocument doc = MaintenanceDocument.from(view);
                mongo.save(doc, MAINTENANCE_COLLECTION);
                recomputeStatsFor(doc.getRegistrationNumber(), doc.getModelName());
            } catch (DataAccessException e) {
                log.warn("MongoDB read model unavailable while projecting maintenance record {}: {}",
                        view.getId(), e.getMessage());
                currentState.set(ReadModelState.STALE);
            }
        }
    }

    @Override
    public void replaceAll(List<AircraftReadView> aircraftViews, List<MaintenanceReadView> maintenanceViews) {
        synchronized (writeLock) {
            try {
                ensureIndexes();

                mongo.remove(new Query(), AIRCRAFT_COLLECTION);
                if (aircraftViews != null) {
                    for (AircraftReadView view : aircraftViews) {
                        AircraftDocument doc = AircraftDocument.from(view);
                        doc.setRegistrationNumber(view.getRegistrationNumber().toUpperCase());
                        mongo.save(doc, AIRCRAFT_COLLECTION);
                    }
                }

                mongo.remove(new Query(), MAINTENANCE_COLLECTION);
                mongo.remove(new Query(), AIRCRAFT_STATS_COLLECTION);
                mongo.remove(new Query(), MODEL_STATS_COLLECTION);

                Set<String> aircraftRegs = new HashSet<>();
                Set<String> models = new HashSet<>();
                if (maintenanceViews != null) {
                    for (MaintenanceReadView view : maintenanceViews) {
                        MaintenanceDocument doc = MaintenanceDocument.from(view);
                        mongo.save(doc, MAINTENANCE_COLLECTION);
                        if (doc.getRegistrationNumber() != null) {
                            aircraftRegs.add(doc.getRegistrationNumber());
                        }
                        if (doc.getModelName() != null) {
                            models.add(doc.getModelName());
                        }
                    }
                }

                for (String reg : aircraftRegs) {
                    recomputeAircraftStats(reg);
                }
                for (String model : models) {
                    recomputeModelStats(model);
                }

                currentState.set(ReadModelState.READY);
                lastSyncAt.set(Instant.now());
                log.info("MongoDB CQRS read model rebuilt: {} aircraft views, {} maintenance views",
                        aircraftViews != null ? aircraftViews.size() : 0,
                        maintenanceViews != null ? maintenanceViews.size() : 0);
            } catch (DataAccessException e) {
                log.warn("Failed to rebuild MongoDB CQRS read model: {}", e.getMessage());
                currentState.set(ReadModelState.STALE);
                throw new ReadModelUnavailableException("MongoDB read model rebuild failed", e);
            }
        }
    }

    @Override
    public Optional<AircraftReadView> findAircraft(String registrationNumber) {
        return read(() -> {
            String reg = registrationNumber.trim().toUpperCase();
            AircraftDocument doc = mongo.findById(reg, AircraftDocument.class, AIRCRAFT_COLLECTION);
            return Optional.ofNullable(doc).map(AircraftDocument::toView);
        });
    }

    @Override
    public List<AircraftReadView> findAllAircraft() {
        return read(() -> mongo.find(new Query().with(Sort.by(Sort.Direction.ASC, "_id")),
                        AircraftDocument.class, AIRCRAFT_COLLECTION)
                .stream()
                .map(AircraftDocument::toView)
                .toList());
    }

    @Override
    public Optional<MaintenanceReadView> findMaintenanceById(Long id) {
        return read(() -> {
            MaintenanceDocument doc = mongo.findById(id, MaintenanceDocument.class, MAINTENANCE_COLLECTION);
            return Optional.ofNullable(doc).map(MaintenanceDocument::toView);
        });
    }

    @Override
    public List<MaintenanceReadView> findMaintenanceByAircraft(String registrationNumber) {
        return read(() -> {
            String reg = registrationNumber.trim().toUpperCase();
            return mongo.find(query(where("registrationNumber").is(reg)), MaintenanceDocument.class, MAINTENANCE_COLLECTION)
                    .stream()
                    .map(MaintenanceDocument::toView)
                    .toList();
        });
    }

    @Override
    public List<MaintenanceReadView> findOngoingMaintenance() {
        return read(() -> {
            Query q = query(where("status").in(MaintenanceStatus.PLANNED.name(), MaintenanceStatus.IN_PROGRESS.name()))
                    .with(Sort.by(Sort.Direction.ASC, "startDate"));
            return mongo.find(q, MaintenanceDocument.class, MAINTENANCE_COLLECTION)
                    .stream()
                    .map(MaintenanceDocument::toView)
                    .toList();
        });
    }

    @Override
    public List<MaintenanceReadView> searchMaintenance(String registrationNumber, String component, LocalDate from, LocalDate to) {
        return read(() -> {
            List<Criteria> filters = new ArrayList<>();
            if (registrationNumber != null && !registrationNumber.isBlank()) {
                filters.add(where("registrationNumber").is(registrationNumber.trim().toUpperCase()));
            }
            if (component != null && !component.isBlank()) {
                filters.add(where("component").is(component.trim().toUpperCase()));
            }
            if (from != null && to != null) {
                filters.add(where("startDate").gte(from).lte(to));
            } else if (from != null) {
                filters.add(where("startDate").gte(from));
            } else if (to != null) {
                filters.add(where("startDate").lte(to));
            }
            Query q = filters.isEmpty() ? new Query() : query(new Criteria().andOperator(filters.toArray(new Criteria[0])));
            return mongo.find(q, MaintenanceDocument.class, MAINTENANCE_COLLECTION)
                    .stream()
                    .map(MaintenanceDocument::toView)
                    .toList();
        });
    }

    @Override
    public List<MaintenanceHoursSummaryDTO> getTotalMaintenanceHoursPerAircraft() {
        return read(() -> mongo.find(
                        new Query().with(Sort.by(Sort.Direction.DESC, "totalExpectedHours")),
                        AircraftMaintenanceStatsDocument.class,
                        AIRCRAFT_STATS_COLLECTION)
                .stream()
                .map(s -> new MaintenanceHoursSummaryDTO(s.getRegistrationNumber(), s.getTotalExpectedHours()))
                .toList());
    }

    @Override
    public List<MaintenanceCostSummaryDTO> getCostReportPerAircraft() {
        return read(() -> mongo.findAll(AircraftMaintenanceStatsDocument.class, AIRCRAFT_STATS_COLLECTION)
                .stream()
                .sorted(Comparator.comparing(AircraftMaintenanceStatsDocument::getTotalActualCost,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(s -> new MaintenanceCostSummaryDTO(s.getRegistrationNumber(), s.getTotalEstimatedCost(), s.getTotalActualCost()))
                .toList());
    }

    @Override
    public List<MaintenanceCostSummaryDTO> getCostReportPerAircraftModel() {
        return read(() -> mongo.findAll(ModelMaintenanceStatsDocument.class, MODEL_STATS_COLLECTION)
                .stream()
                .sorted(Comparator.comparing(ModelMaintenanceStatsDocument::getTotalActualCost,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(s -> new MaintenanceCostSummaryDTO(s.getModelName(), s.getTotalEstimatedCost(), s.getTotalActualCost()))
                .toList());
    }

    @Override
    public List<MaintenanceTurnaroundSummaryDTO> getAverageTurnaroundPerAircraftModel() {
        return read(() -> mongo.findAll(ModelMaintenanceStatsDocument.class, MODEL_STATS_COLLECTION)
                .stream()
                .filter(s -> s.getAvgTurnaroundHours() != null)
                .sorted(Comparator.comparing(ModelMaintenanceStatsDocument::getAvgTurnaroundHours,
                        Comparator.reverseOrder()))
                .map(s -> new MaintenanceTurnaroundSummaryDTO(s.getModelName(), s.getAvgTurnaroundHours()))
                .toList());
    }

    private void ensureIndexes() {
        mongo.indexOps(MAINTENANCE_COLLECTION)
                .ensureIndex(new Index().on("registrationNumber", Sort.Direction.ASC));
        mongo.indexOps(MAINTENANCE_COLLECTION)
                .ensureIndex(new Index().on("status", Sort.Direction.ASC).on("startDate", Sort.Direction.ASC));
        mongo.indexOps(MAINTENANCE_COLLECTION)
                .ensureIndex(new Index().on("modelName", Sort.Direction.ASC));
    }

    private void recomputeStatsFor(String registrationNumber, String modelName) {
        if (registrationNumber != null) {
            recomputeAircraftStats(registrationNumber);
        }
        if (modelName != null) {
            recomputeModelStats(modelName);
        }
    }

    private void recomputeAircraftStats(String registrationNumber) {
        List<MaintenanceDocument> records = mongo.find(
                query(where("registrationNumber").is(registrationNumber)),
                MaintenanceDocument.class,
                MAINTENANCE_COLLECTION);

        if (records.isEmpty()) {
            mongo.remove(query(where("_id").is(registrationNumber)), AIRCRAFT_STATS_COLLECTION);
            return;
        }

        double totalHours = 0.0;
        Double estCost = null;
        Double actCost = null;
        for (MaintenanceDocument r : records) {
            if (r.getExpectedDurationHours() != null) {
                totalHours += r.getExpectedDurationHours();
            }
            if (r.getEstimatedCost() != null) {
                estCost = (estCost == null ? 0.0 : estCost) + r.getEstimatedCost();
            }
            if (r.getActualCost() != null) {
                actCost = (actCost == null ? 0.0 : actCost) + r.getActualCost();
            }
        }
        mongo.save(new AircraftMaintenanceStatsDocument(registrationNumber, totalHours, estCost, actCost),
                AIRCRAFT_STATS_COLLECTION);
    }

    private void recomputeModelStats(String modelName) {
        List<MaintenanceDocument> records = mongo.find(
                query(where("modelName").is(modelName)),
                MaintenanceDocument.class,
                MAINTENANCE_COLLECTION);

        if (records.isEmpty()) {
            mongo.remove(query(where("_id").is(modelName)), MODEL_STATS_COLLECTION);
            return;
        }

        Double estCost = null;
        Double actCost = null;
        double turnaroundSum = 0.0;
        int turnaroundCount = 0;

        for (MaintenanceDocument r : records) {
            if (r.getEstimatedCost() != null) {
                estCost = (estCost == null ? 0.0 : estCost) + r.getEstimatedCost();
            }
            if (r.getActualCost() != null) {
                actCost = (actCost == null ? 0.0 : actCost) + r.getActualCost();
            }
            if (MaintenanceStatus.COMPLETED.name().equals(r.getStatus()) && r.getActualDurationHours() != null) {
                turnaroundSum += r.getActualDurationHours();
                turnaroundCount++;
            }
        }
        Double avgTurnaround = turnaroundCount > 0 ? turnaroundSum / turnaroundCount : null;
        mongo.save(new ModelMaintenanceStatsDocument(modelName, estCost, actCost, avgTurnaround),
                MODEL_STATS_COLLECTION);
    }

    private <T> T read(Supplier<T> query) {
        if (!isReady()) {
            throw new ReadModelUnavailableException("Read model state is " + currentState.get());
        }
        try {
            return query.get();
        } catch (DataAccessException e) {
            log.warn("MongoDB read query failed; marking read model STALE: {}", e.getMessage());
            currentState.set(ReadModelState.STALE);
            throw new ReadModelUnavailableException("MongoDB read query failed", e);
        }
    }
}
