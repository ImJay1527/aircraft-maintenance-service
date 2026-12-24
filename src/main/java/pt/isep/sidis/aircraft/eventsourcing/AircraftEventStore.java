package pt.isep.sidis.aircraft.eventsourcing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraft.common.exceptions.ConcurrencyConflictException;
import pt.isep.sidis.aircraft.common.exceptions.ResourceNotFoundException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Append-only Event Store for the Aircraft aggregate.
 * Supports optimistic concurrency control, automatic snapshotting every N events
 * (Group 8: N = 5 + (8 mod 7) = 6), JWT principal audit recording, and temporal reconstruction.
 */
@Service
public class AircraftEventStore {

    private static final Logger logger = LoggerFactory.getLogger(AircraftEventStore.class);

    public record LoadedStream(AircraftState state, boolean usedSnapshot, long snapshotVersion, int deltaEventsReplayed) {
    }

    private final StoredAircraftEventRepository eventRepository;
    private final AircraftSnapshotRepository snapshotRepository;
    private final AircraftEventUpcaster upcaster;
    private final EventPrincipalResolver principalResolver;
    private final ObjectMapper objectMapper;
    private final int snapshotInterval;

    public AircraftEventStore(StoredAircraftEventRepository eventRepository,
                              AircraftSnapshotRepository snapshotRepository,
                              AircraftEventUpcaster upcaster,
                              EventPrincipalResolver principalResolver,
                              ObjectMapper objectMapper,
                              @Value("${aisafe.eventsourcing.snapshot-interval:6}") int snapshotInterval) {
        this.eventRepository = eventRepository;
        this.snapshotRepository = snapshotRepository;
        this.upcaster = upcaster;
        this.principalResolver = principalResolver;
        this.objectMapper = objectMapper;
        this.snapshotInterval = snapshotInterval > 0 ? snapshotInterval : 6;
    }

    @Transactional
    public StoredAircraftEvent appendEvent(String streamId,
                                           long expectedVersion,
                                           String eventType,
                                           Map<String, Object> payload,
                                           String correlationId) {
        return appendEvent(streamId, expectedVersion, eventType, payload, correlationId, Instant.now(), null);
    }

    @Transactional
    public StoredAircraftEvent appendEvent(String streamId,
                                           long expectedVersion,
                                           String eventType,
                                           Map<String, Object> payload,
                                           String correlationId,
                                           String causedByOverride) {
        return appendEvent(streamId, expectedVersion, eventType, payload, correlationId, Instant.now(), causedByOverride);
    }

    @Transactional
    public StoredAircraftEvent appendEvent(String streamId,
                                           long expectedVersion,
                                           String eventType,
                                           Map<String, Object> payload,
                                           String correlationId,
                                           Instant occurredAt) {
        return appendEvent(streamId, expectedVersion, eventType, payload, correlationId, occurredAt, null);
    }

    @Transactional
    public StoredAircraftEvent appendEvent(String streamId,
                                           long expectedVersion,
                                           String eventType,
                                           Map<String, Object> payload,
                                           String correlationId,
                                           Instant occurredAt,
                                           String causedByOverride) {
        if (streamId == null || streamId.isBlank()) {
            throw new IllegalArgumentException("streamId must not be blank");
        }
        String normalizedStream = streamId.trim().toUpperCase();

        long currentVersion = eventRepository.findTopByStreamIdOrderByVersionDesc(normalizedStream)
                .map(StoredAircraftEvent::getVersion)
                .orElse(0L);

        if (currentVersion != expectedVersion) {
            throw new ConcurrencyConflictException(normalizedStream, expectedVersion);
        }

        long nextVersion = expectedVersion + 1;
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payload != null ? payload : Map.of());
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize event payload for " + eventType, e);
        }

        String causedBy = (causedByOverride != null && !causedByOverride.isBlank())
                ? causedByOverride.trim()
                : principalResolver.currentPrincipal();

        StoredAircraftEvent event = new StoredAircraftEvent(
                UUID.randomUUID(),
                normalizedStream,
                nextVersion,
                eventType,
                AircraftEventTypes.CURRENT_SCHEMA_VERSION,
                payloadJson,
                causedBy,
                correlationId,
                occurredAt != null ? occurredAt : Instant.now()
        );

        StoredAircraftEvent saved;
        try {
            saved = eventRepository.saveAndFlush(event);
        } catch (DataIntegrityViolationException ex) {
            throw new ConcurrencyConflictException(normalizedStream, expectedVersion);
        }

        if (nextVersion % snapshotInterval == 0) {
            AircraftState currentState = loadState(normalizedStream);
            saveSnapshot(normalizedStream, currentState);
        }

        return saved;
    }

    @Transactional(readOnly = true)
    public AircraftState loadState(String streamId) {
        return loadStateWithStats(streamId).state();
    }

    @Transactional(readOnly = true)
    public LoadedStream loadStateWithStats(String streamId) {
        String normalizedStream = normalizeStreamId(streamId);
        Optional<AircraftSnapshot> snapshotOpt = snapshotRepository.findById(normalizedStream);

        AircraftState state;
        boolean usedSnapshot = false;
        long snapshotVersion = 0L;
        List<StoredAircraftEvent> events;

        if (snapshotOpt.isPresent()) {
            AircraftSnapshot snapshot = snapshotOpt.get();
            state = deserializeSnapshot(snapshot.getStateJson());
            snapshotVersion = snapshot.getVersion();
            usedSnapshot = true;
            events = eventRepository.findByStreamIdAndVersionGreaterThanOrderByVersionAsc(normalizedStream, snapshotVersion);
        } else {
            state = new AircraftState();
            events = eventRepository.findByStreamIdOrderByVersionAsc(normalizedStream);
            if (events.isEmpty()) {
                throw new ResourceNotFoundException("No event stream found for aircraft: " + normalizedStream);
            }
        }

        for (StoredAircraftEvent event : events) {
            state.apply(
                    event.getEventType(),
                    upcaster.upcastPayload(event),
                    event.getVersion(),
                    event.getCausedBy(),
                    event.getOccurredAt()
            );
        }

        return new LoadedStream(state, usedSnapshot, snapshotVersion, events.size());
    }

    @Transactional(readOnly = true)
    public AircraftState loadStateAt(String streamId, Instant at) {
        if (at == null) {
            return loadState(streamId);
        }
        String normalizedStream = normalizeStreamId(streamId);
        List<StoredAircraftEvent> events = eventRepository
                .findByStreamIdAndOccurredAtLessThanEqualOrderByVersionAsc(normalizedStream, at);

        if (events.isEmpty()) {
            throw new ResourceNotFoundException(
                    "No state found for aircraft '" + normalizedStream + "' at or before " + at);
        }

        AircraftState state = new AircraftState();
        for (StoredAircraftEvent event : events) {
            state.apply(
                    event.getEventType(),
                    upcaster.upcastPayload(event),
                    event.getVersion(),
                    event.getCausedBy(),
                    event.getOccurredAt()
            );
        }
        return state;
    }

    @Transactional(readOnly = true)
    public List<StoredAircraftEvent> listEvents(String streamId) {
        String normalizedStream = normalizeStreamId(streamId);
        List<StoredAircraftEvent> events = eventRepository.findByStreamIdOrderByVersionAsc(normalizedStream);
        if (events.isEmpty()) {
            throw new ResourceNotFoundException("No event stream found for aircraft: " + normalizedStream);
        }
        return events;
    }

    @Transactional(readOnly = true)
    public AircraftState replayAllFromScratch(String streamId) {
        String normalizedStream = normalizeStreamId(streamId);
        List<StoredAircraftEvent> events = eventRepository.findByStreamIdOrderByVersionAsc(normalizedStream);
        if (events.isEmpty()) {
            throw new ResourceNotFoundException("No event stream found for aircraft: " + normalizedStream);
        }
        AircraftState state = new AircraftState();
        for (StoredAircraftEvent event : events) {
            state.apply(
                    event.getEventType(),
                    upcaster.upcastPayload(event),
                    event.getVersion(),
                    event.getCausedBy(),
                    event.getOccurredAt()
            );
        }
        return state;
    }

    @Transactional(readOnly = true)
    public List<String> listAllStreamIds() {
        return eventRepository.findDistinctStreamIds();
    }

    @Transactional(readOnly = true)
    public long currentVersion(String streamId) {
        return eventRepository.findTopByStreamIdOrderByVersionDesc(normalizeStreamId(streamId))
                .map(StoredAircraftEvent::getVersion)
                .orElse(0L);
    }

    public int getSnapshotInterval() {
        return snapshotInterval;
    }

    private void saveSnapshot(String streamId, AircraftState state) {
        try {
            String json = objectMapper.writeValueAsString(state);
            AircraftSnapshot snapshot = snapshotRepository.findById(streamId)
                    .orElse(new AircraftSnapshot(streamId, state.getVersion(), json, Instant.now()));
            snapshot.setVersion(state.getVersion());
            snapshot.setStateJson(json);
            snapshot.setUpdatedAt(Instant.now());
            snapshotRepository.save(snapshot);
            logger.info("Saved snapshot for aircraft stream {} at version {} (interval={})",
                    streamId, state.getVersion(), snapshotInterval);
        } catch (Exception e) {
            logger.warn("Failed to save snapshot for stream {} at version {}: {}",
                    streamId, state.getVersion(), e.getMessage());
        }
    }

    private AircraftState deserializeSnapshot(String stateJson) {
        try {
            return objectMapper.readValue(stateJson, AircraftState.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize aircraft snapshot", e);
        }
    }

    private static String normalizeStreamId(String streamId) {
        if (streamId == null || streamId.isBlank()) {
            throw new IllegalArgumentException("streamId must not be blank");
        }
        return streamId.trim().toUpperCase();
    }
}
