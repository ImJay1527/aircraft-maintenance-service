package pt.isep.sidis.aircraft.saga;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import pt.isep.sidis.aircraft.common.exceptions.ConcurrencyConflictException;
import pt.isep.sidis.aircraft.common.exceptions.ResourceNotFoundException;
import pt.isep.sidis.aircraft.domain.AircraftStatus;
import pt.isep.sidis.aircraft.domain.MaintenanceRecord;
import pt.isep.sidis.aircraft.eventsourcing.*;
import pt.isep.sidis.aircraft.messaging.ProcessedEvent;
import pt.isep.sidis.aircraft.messaging.ProcessedEventRepository;
import pt.isep.sidis.aircraft.repositories.MaintenanceRecordRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Domain service implementing step T3 of the orchestrated SFO Saga ("Schedule Flight Operation")
 * and its semantic compensation (ReleaseAircraft).
 *
 * Isolation countermeasures implemented:
 *  1. Semantic lock via persisted reservation windows (AircraftReserved events in AircraftState).
 *  2. Optimistic concurrency control (expectedVersion on shared Event Store) with fresh-transaction re-read.
 */
@Service
public class AircraftReservationService {

    private static final Logger logger = LoggerFactory.getLogger(AircraftReservationService.class);
    private static final int MAX_CONCURRENCY_RETRIES = 5;

    public enum DecisionStatus {
        RESERVED,
        REJECTED,
        RELEASED
    }

    public record ReservationDecision(
            String sagaId,
            String aircraftRegistration,
            DecisionStatus status,
            String reason
    ) {
    }

    private final AircraftEventStore eventStore;
    private final AircraftProjectionService projectionService;
    private final MaintenanceRecordRepository maintenanceRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final TransactionTemplate transactionTemplate;
    private final int minTurnaroundMinutes;

    public AircraftReservationService(AircraftEventStore eventStore,
                                      AircraftProjectionService projectionService,
                                      MaintenanceRecordRepository maintenanceRepository,
                                      ProcessedEventRepository processedEventRepository,
                                      TransactionTemplate transactionTemplate,
                                      @Value("${aisafe.saga.min-turnaround-minutes:38}") int minTurnaroundMinutes) {
        this.eventStore = eventStore;
        this.projectionService = projectionService;
        this.maintenanceRepository = maintenanceRepository;
        this.processedEventRepository = processedEventRepository;
        this.transactionTemplate = transactionTemplate;
        this.minTurnaroundMinutes = minTurnaroundMinutes > 0 ? minTurnaroundMinutes : 38;
    }

    public int getMinTurnaroundMinutes() {
        return minTurnaroundMinutes;
    }

    public ReservationDecision reserveAircraft(String sagaId,
                                               String eventId,
                                               String registration,
                                               String flightNumber,
                                               Instant departureTime,
                                               Instant arrivalTime) {
        return reserveAircraft(sagaId, eventId, registration, flightNumber, departureTime, arrivalTime, null);
    }

    public ReservationDecision reserveAircraft(String sagaId,
                                               String eventId,
                                               String registration,
                                               String flightNumber,
                                               Instant departureTime,
                                               Instant arrivalTime,
                                               String requestedBy) {
        if (sagaId == null || sagaId.isBlank()) {
            return new ReservationDecision(sagaId, registration, DecisionStatus.REJECTED, "Missing sagaId");
        }
        if (registration == null || registration.isBlank()) {
            return new ReservationDecision(sagaId, registration, DecisionStatus.REJECTED, "Missing aircraftRegistration");
        }
        if (departureTime == null || arrivalTime == null || !arrivalTime.isAfter(departureTime)) {
            return new ReservationDecision(sagaId, registration, DecisionStatus.REJECTED,
                    "Invalid flight window: arrival must be after departure");
        }

        String reg = registration.trim().toUpperCase();

        for (int attempt = 1; attempt <= MAX_CONCURRENCY_RETRIES; attempt++) {
            try {
                ReservationDecision decision = transactionTemplate.execute(status ->
                        attemptReserveInTransaction(sagaId, eventId, reg, flightNumber, departureTime, arrivalTime, requestedBy)
                );
                if (decision != null) {
                    return decision;
                }
            } catch (ConcurrencyConflictException ex) {
                logger.info("Optimistic concurrency conflict reserving aircraft {} for saga {} (attempt {}/{}). Re-reading state.",
                        reg, sagaId, attempt, MAX_CONCURRENCY_RETRIES);
                if (attempt == MAX_CONCURRENCY_RETRIES) {
                    return new ReservationDecision(sagaId, reg, DecisionStatus.REJECTED,
                            "Concurrent modification conflict after maximum retries");
                }
            }
        }

        return new ReservationDecision(sagaId, reg, DecisionStatus.REJECTED, "Unable to complete aircraft reservation");
    }

    public ReservationDecision releaseReservation(String sagaId,
                                                  String eventId,
                                                  String registration,
                                                  String reason) {
        return releaseReservation(sagaId, eventId, registration, reason, null);
    }

    public ReservationDecision releaseReservation(String sagaId,
                                                  String eventId,
                                                  String registration,
                                                  String reason,
                                                  String requestedBy) {
        if (sagaId == null || sagaId.isBlank() || registration == null || registration.isBlank()) {
            return new ReservationDecision(sagaId, registration, DecisionStatus.RELEASED,
                    "No-op compensation: missing sagaId or registration");
        }

        String reg = registration.trim().toUpperCase();

        for (int attempt = 1; attempt <= MAX_CONCURRENCY_RETRIES; attempt++) {
            try {
                ReservationDecision decision = transactionTemplate.execute(status ->
                        attemptReleaseInTransaction(sagaId, eventId, reg, reason, requestedBy)
                );
                if (decision != null) {
                    return decision;
                }
            } catch (ConcurrencyConflictException ex) {
                logger.info("Optimistic concurrency conflict releasing reservation {} on aircraft {} (attempt {}/{}). Retrying.",
                        sagaId, reg, attempt, MAX_CONCURRENCY_RETRIES);
                if (attempt == MAX_CONCURRENCY_RETRIES) {
                    throw ex;
                }
            }
        }

        return new ReservationDecision(sagaId, reg, DecisionStatus.RELEASED, "Released");
    }

    private ReservationDecision attemptReserveInTransaction(String sagaId,
                                                            String eventId,
                                                            String reg,
                                                            String flightNumber,
                                                            Instant departureTime,
                                                            Instant arrivalTime,
                                                            String requestedBy) {
        if (eventId != null && !eventId.isBlank()) {
            var existingProcessed = processedEventRepository.findByEventId(eventId);
            if (existingProcessed.isPresent()) {
                logger.info("Idempotent consumer: ignoring duplicate reserve eventId [{}] for saga {}", eventId, sagaId);
                boolean previouslyRejected = existingProcessed.get().getEventType() != null
                        && existingProcessed.get().getEventType().endsWith(":" + DecisionStatus.REJECTED.name());
                return new ReservationDecision(
                        sagaId,
                        reg,
                        previouslyRejected ? DecisionStatus.REJECTED : DecisionStatus.RESERVED,
                        previouslyRejected ? "Already rejected (idempotent)" : "Already processed (idempotent)"
                );
            }
        }

        projectionService.ensureEventStreamInitialized(reg);

        AircraftState state;
        try {
            state = eventStore.loadState(reg);
        } catch (ResourceNotFoundException ex) {
            recordProcessedEventIfPresent(eventId, "ReserveAircraftCommand:" + DecisionStatus.REJECTED.name());
            return new ReservationDecision(sagaId, reg, DecisionStatus.REJECTED, "Aircraft not found: " + reg);
        }

        // Natural idempotency by sagaId (reservationId)
        if (state.getActiveReservations().containsKey(sagaId)) {
            recordProcessedEventIfPresent(eventId, "ReserveAircraftCommand:" + DecisionStatus.RESERVED.name());
            return new ReservationDecision(sagaId, reg, DecisionStatus.RESERVED, "Reservation already exists for saga");
        }

        if (state.getStatus() == AircraftStatus.UNDER_MAINTENANCE || state.getStatus() == AircraftStatus.INACTIVE) {
            recordProcessedEventIfPresent(eventId, "ReserveAircraftCommand:" + DecisionStatus.REJECTED.name());
            return new ReservationDecision(sagaId, reg, DecisionStatus.REJECTED,
                    "Aircraft " + reg + " is not airworthy (status: " + state.getStatus() + ")");
        }

        String maintenanceConflict = checkMaintenanceConflicts(reg, state, departureTime, arrivalTime);
        if (maintenanceConflict != null) {
            recordProcessedEventIfPresent(eventId, "ReserveAircraftCommand:" + DecisionStatus.REJECTED.name());
            return new ReservationDecision(sagaId, reg, DecisionStatus.REJECTED, maintenanceConflict);
        }

        Duration turnaround = Duration.ofMinutes(minTurnaroundMinutes);
        for (AircraftState.ReservationWindow existing : state.getActiveReservations().values()) {
            boolean startsAfterWithTurnaround = !departureTime.isBefore(existing.arrivalTime().plus(turnaround));
            boolean endsBeforeWithTurnaround = !arrivalTime.plus(turnaround).isAfter(existing.departureTime());
            if (!startsAfterWithTurnaround && !endsBeforeWithTurnaround) {
                recordProcessedEventIfPresent(eventId, "ReserveAircraftCommand:" + DecisionStatus.REJECTED.name());
                return new ReservationDecision(sagaId, reg, DecisionStatus.REJECTED,
                        "Turnaround violation (< " + minTurnaroundMinutes + " min) with reservation "
                                + existing.reservationId() + " [" + existing.departureTime() + " .. " + existing.arrivalTime() + "]");
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reservationId", sagaId);
        payload.put("flightNumber", flightNumber != null ? flightNumber : sagaId);
        payload.put("departureTime", departureTime.toString());
        payload.put("arrivalTime", arrivalTime.toString());

        eventStore.appendEvent(reg, state.getVersion(), AircraftEventTypes.AIRCRAFT_RESERVED, payload, sagaId, requestedBy);
        projectionService.syncFromEventStore(reg);
        recordProcessedEventIfPresent(eventId, "ReserveAircraftCommand:" + DecisionStatus.RESERVED.name());

        logger.info("Reserved aircraft {} for saga {} [{} .. {}] (min turnaround {} min, requestedBy={})",
                reg, sagaId, departureTime, arrivalTime, minTurnaroundMinutes, requestedBy);
        return new ReservationDecision(sagaId, reg, DecisionStatus.RESERVED, "Aircraft reserved for flight window");
    }

    private ReservationDecision attemptReleaseInTransaction(String sagaId,
                                                            String eventId,
                                                            String reg,
                                                            String reason,
                                                            String requestedBy) {
        if (eventId != null && !eventId.isBlank() && processedEventRepository.existsByEventId(eventId)) {
            logger.info("Idempotent consumer: ignoring duplicate release eventId [{}] for saga {}", eventId, sagaId);
            return new ReservationDecision(sagaId, reg, DecisionStatus.RELEASED, "Already released (idempotent)");
        }

        if (eventStore.currentVersion(reg) == 0L) {
            recordProcessedEventIfPresent(eventId, "ReleaseAircraftCommand");
            return new ReservationDecision(sagaId, reg, DecisionStatus.RELEASED, "No stream to compensate");
        }

        AircraftState state = eventStore.loadState(reg);
        if (!state.getActiveReservations().containsKey(sagaId)) {
            recordProcessedEventIfPresent(eventId, "ReleaseAircraftCommand");
            return new ReservationDecision(sagaId, reg, DecisionStatus.RELEASED,
                    "Reservation not active (already released or never created)");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reservationId", sagaId);
        payload.put("reason", (reason != null && !reason.isBlank()) ? reason : "SFO Saga compensation");

        eventStore.appendEvent(reg, state.getVersion(), AircraftEventTypes.RESERVATION_RELEASED, payload, sagaId, requestedBy);
        projectionService.syncFromEventStore(reg);
        recordProcessedEventIfPresent(eventId, "ReleaseAircraftCommand");

        logger.info("Released reservation {} for aircraft {} (compensation, requestedBy={})", sagaId, reg, requestedBy);
        return new ReservationDecision(sagaId, reg, DecisionStatus.RELEASED, "Aircraft reservation released");
    }

    private String checkMaintenanceConflicts(String reg,
                                             AircraftState state,
                                             Instant departureTime,
                                             Instant arrivalTime) {
        List<MaintenanceRecord> records = maintenanceRepository.findByAircraft_RegistrationNumber(reg);
        LocalDate flightStartDate = departureTime.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate flightEndDate = arrivalTime.atZone(ZoneOffset.UTC).toLocalDate();

        for (MaintenanceRecord record : records) {
            if (record.isOngoing()) {
                double expectedHours = record.getExpectedDurationHours() != null && record.getExpectedDurationHours() > 0
                        ? record.getExpectedDurationHours()
                        : 24.0;
                long spanDays = Math.max(0L, (long) Math.ceil(expectedHours / 24.0) - 1L);
                LocalDate maintStart = record.getStartDate();
                LocalDate maintEnd = maintStart.plusDays(spanDays);
                boolean overlaps = !flightEndDate.isBefore(maintStart) && !flightStartDate.isAfter(maintEnd);
                if (overlaps) {
                    return "Maintenance record #" + record.getId() + " (" + record.getStatus()
                            + ") overlaps requested flight window [" + maintStart + " .. " + maintEnd + "]";
                }
            }
        }

        OptionalDueCheck dueConflict = records.stream()
                .filter(r -> r.getNextMaintenanceDueDate() != null || r.getNextMaintenanceDueHours() != null)
                .max(Comparator.comparing(MaintenanceRecord::getStartDate))
                .map(latest -> evaluateMaintenanceDue(latest, state, flightEndDate, departureTime, arrivalTime))
                .orElse(null);

        return dueConflict != null ? dueConflict.message() : null;
    }

    private record OptionalDueCheck(String message) {
    }

    private OptionalDueCheck evaluateMaintenanceDue(MaintenanceRecord latest,
                                                    AircraftState state,
                                                    LocalDate flightEndDate,
                                                    Instant departureTime,
                                                    Instant arrivalTime) {
        if (latest.getNextMaintenanceDueDate() != null && !flightEndDate.isBefore(latest.getNextMaintenanceDueDate())) {
            return new OptionalDueCheck("Maintenance is due by " + latest.getNextMaintenanceDueDate()
                    + ", which falls within or before flight window ending " + flightEndDate);
        }
        double flightHours = Duration.between(departureTime, arrivalTime).toMinutes() / 60.0;
        if (latest.getNextMaintenanceDueHours() != null
                && state.getTotalFlightHours() + flightHours > latest.getNextMaintenanceDueHours()) {
            return new OptionalDueCheck("Aircraft would exceed maintenance due threshold of "
                    + latest.getNextMaintenanceDueHours() + " flight hours");
        }
        return null;
    }

    private void recordProcessedEventIfPresent(String eventId, String eventType) {
        if (eventId != null && !eventId.isBlank() && !processedEventRepository.existsByEventId(eventId)) {
            processedEventRepository.save(new ProcessedEvent(eventId, eventType, Instant.now()));
        }
    }
}
