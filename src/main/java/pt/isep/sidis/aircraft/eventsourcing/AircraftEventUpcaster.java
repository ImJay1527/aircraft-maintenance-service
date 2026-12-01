package pt.isep.sidis.aircraft.eventsourcing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Handles backward-compatible evolution of stored event schemas.
 * Old event payloads are upcasted in memory during replay without mutating
 * the immutable append-only event log.
 */
@Component
public class AircraftEventUpcaster {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private final ObjectMapper objectMapper;

    public AircraftEventUpcaster(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> upcastPayload(StoredAircraftEvent event) {
        try {
            Map<String, Object> payload = new HashMap<>(objectMapper.readValue(event.getPayload(), MAP_TYPE));
            if (AircraftEventTypes.AIRCRAFT_REGISTERED.equals(event.getEventType()) && event.getSchemaVersion() <= 1) {
                payload.putIfAbsent("activeConfigurationName", "Economy");
                payload.putIfAbsent("status", "AVAILABLE");
            }
            return payload;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize payload for event " + event.getEventId(), e);
        }
    }
}
