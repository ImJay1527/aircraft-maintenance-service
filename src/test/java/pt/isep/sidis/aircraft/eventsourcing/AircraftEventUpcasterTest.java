package pt.isep.sidis.aircraft.eventsourcing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies backward-compatible in-memory schema upcasting of immutable stored events.
 */
class AircraftEventUpcasterTest {

    private AircraftEventUpcaster upcaster;

    @BeforeEach
    void setUp() {
        upcaster = new AircraftEventUpcaster(new ObjectMapper());
    }

    @Test
    void upcastsLegacyV1AircraftRegisteredEventWithoutMutatingStoredPayload() {
        String legacyJson = "{\"registrationNumber\":\"CS-OLD1\",\"modelName\":\"A320neo\"}";
        StoredAircraftEvent stored = new StoredAircraftEvent(
                UUID.randomUUID(),
                "CS-OLD1",
                1L,
                AircraftEventTypes.AIRCRAFT_REGISTERED,
                1,
                legacyJson,
                "legacy-import",
                "corr-1",
                Instant.parse("2025-01-10T10:00:00Z")
        );

        Map<String, Object> upcasted = upcaster.upcastPayload(stored);

        assertThat(upcasted.get("registrationNumber")).isEqualTo("CS-OLD1");
        assertThat(upcasted.get("modelName")).isEqualTo("A320neo");
        assertThat(upcasted.get("activeConfigurationName")).isEqualTo("Economy");
        assertThat(upcasted.get("status")).isEqualTo("AVAILABLE");
        // Stored event remains strictly immutable
        assertThat(stored.getPayload()).isEqualTo(legacyJson);
    }

    @Test
    void preservesExplicitFieldsInLegacyV1AircraftRegisteredEvent() {
        String legacyJson = "{\"registrationNumber\":\"CS-OLD2\",\"activeConfigurationName\":\"Business\",\"status\":\"INACTIVE\"}";
        StoredAircraftEvent stored = new StoredAircraftEvent(
                UUID.randomUUID(),
                "CS-OLD2",
                1L,
                AircraftEventTypes.AIRCRAFT_REGISTERED,
                1,
                legacyJson,
                "legacy-import",
                "corr-2",
                Instant.now()
        );

        Map<String, Object> upcasted = upcaster.upcastPayload(stored);

        assertThat(upcasted.get("activeConfigurationName")).isEqualTo("Business");
        assertThat(upcasted.get("status")).isEqualTo("INACTIVE");
    }

    @Test
    void doesNotInjectDefaultsForCurrentSchemaVersionOrOtherEventTypes() {
        String v2Json = "{\"registrationNumber\":\"CS-NEW1\"}";
        StoredAircraftEvent v2Event = new StoredAircraftEvent(
                UUID.randomUUID(),
                "CS-NEW1",
                1L,
                AircraftEventTypes.AIRCRAFT_REGISTERED,
                2,
                v2Json,
                "admin",
                "corr-3",
                Instant.now()
        );
        Map<String, Object> v2Payload = upcaster.upcastPayload(v2Event);
        assertThat(v2Payload).doesNotContainKeys("activeConfigurationName", "status");

        StoredAircraftEvent otherEvent = new StoredAircraftEvent(
                UUID.randomUUID(),
                "CS-NEW1",
                2L,
                AircraftEventTypes.FLIGHT_HOURS_RECORDED,
                1,
                "{\"hoursAdded\":2.5}",
                "flightops",
                "corr-4",
                Instant.now()
        );
        Map<String, Object> otherPayload = upcaster.upcastPayload(otherEvent);
        assertThat(otherPayload).containsEntry("hoursAdded", 2.5)
                .doesNotContainKeys("activeConfigurationName", "status");
    }

    @Test
    void rejectsMalformedJsonPayload() {
        StoredAircraftEvent bad = new StoredAircraftEvent(
                UUID.randomUUID(),
                "CS-BAD",
                1L,
                AircraftEventTypes.AIRCRAFT_REGISTERED,
                1,
                "{invalid-json",
                "admin",
                "corr-5",
                Instant.now()
        );

        assertThatThrownBy(() -> upcaster.upcastPayload(bad))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to deserialize payload");
    }
}
