package pt.isep.sidis.aircraft.eventsourcing;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * Immutable, append-only domain event persisted in the shared Aircraft Event Store.
 * Enforces unique (stream_id, version) to guarantee optimistic concurrency control.
 */
@Entity
@Table(
    name = "aircraft_events",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_aircraft_event_stream_version", columnNames = {"stream_id", "version"})
    },
    indexes = {
        @Index(name = "idx_aircraft_events_stream_occurred", columnList = "stream_id, occurred_at")
    }
)
public class StoredAircraftEvent {

    @Id
    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "stream_id", length = 30, nullable = false, updatable = false)
    private String streamId;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "event_type", length = 100, nullable = false, updatable = false)
    private String eventType;

    @Column(name = "schema_version", nullable = false, updatable = false)
    private int schemaVersion;

    @Column(name = "payload", columnDefinition = "TEXT", nullable = false, updatable = false)
    private String payload;

    @Column(name = "caused_by", length = 150, nullable = false, updatable = false)
    private String causedBy;

    @Column(name = "correlation_id", length = 100, updatable = false)
    private String correlationId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected StoredAircraftEvent() {
    }

    public StoredAircraftEvent(UUID eventId,
                               String streamId,
                               long version,
                               String eventType,
                               int schemaVersion,
                               String payload,
                               String causedBy,
                               String correlationId,
                               Instant occurredAt) {
        this.eventId = eventId != null ? eventId : UUID.randomUUID();
        this.streamId = streamId != null ? streamId.toUpperCase() : null;
        this.version = version;
        this.eventType = eventType;
        this.schemaVersion = schemaVersion;
        this.payload = payload;
        this.causedBy = (causedBy != null && !causedBy.isBlank()) ? causedBy : "system";
        this.correlationId = correlationId;
        this.occurredAt = occurredAt != null ? occurredAt : Instant.now();
    }

    public UUID getEventId() { return eventId; }
    public String getStreamId() { return streamId; }
    public long getVersion() { return version; }
    public String getEventType() { return eventType; }
    public int getSchemaVersion() { return schemaVersion; }
    public String getPayload() { return payload; }
    public String getCausedBy() { return causedBy; }
    public String getCorrelationId() { return correlationId; }
    public Instant getOccurredAt() { return occurredAt; }
}
