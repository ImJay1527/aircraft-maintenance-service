package pt.isep.sidis.aircraft.api.dto;

import pt.isep.sidis.aircraft.eventsourcing.StoredAircraftEvent;

import java.time.Instant;
import java.util.UUID;

public record StoredAircraftEventDTO(
        UUID eventId,
        String streamId,
        long version,
        String eventType,
        int schemaVersion,
        String causedBy,
        String correlationId,
        Instant occurredAt,
        String payload
) {
    public static StoredAircraftEventDTO fromEntity(StoredAircraftEvent e) {
        return new StoredAircraftEventDTO(
                e.getEventId(),
                e.getStreamId(),
                e.getVersion(),
                e.getEventType(),
                e.getSchemaVersion(),
                e.getCausedBy(),
                e.getCorrelationId(),
                e.getOccurredAt(),
                e.getPayload()
        );
    }
}
