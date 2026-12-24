package pt.isep.sidis.aircraft.saga;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/**
 * Inbound AMQP command for SFO Saga Step T3 (ReserveAircraft or ReleaseAircraft compensation).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SfoSagaT3Command(
        String sagaId,
        String eventId,
        String step,
        @JsonAlias({"action", "commandType", "type"})
        String action,
        @JsonAlias({"aircraftRegistration", "registration", "registrationNumber"})
        String aircraftRegistration,
        String flightNumber,
        @JsonAlias({"departure", "departureTime", "scheduledDeparture"})
        Instant departure,
        @JsonAlias({"arrival", "arrivalTime", "scheduledArrival"})
        Instant arrival,
        String reason,
        @JsonAlias({"requestedBy", "actorId", "causedBy"})
        String requestedBy
) {
    public SfoSagaT3Command(String sagaId,
                            String eventId,
                            String step,
                            String action,
                            String aircraftRegistration,
                            String flightNumber,
                            Instant departure,
                            Instant arrival,
                            String reason) {
        this(sagaId, eventId, step, action, aircraftRegistration, flightNumber, departure, arrival, reason, null);
    }

    public boolean isCompensation() {
        return "ReleaseAircraft".equalsIgnoreCase(action)
                || "COMPENSATE".equalsIgnoreCase(action)
                || "T3_COMPENSATE".equalsIgnoreCase(step);
    }
}
