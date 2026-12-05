package pt.isep.sidis.aircraft.saga;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Outbound AMQP reply emitted after processing SFO Saga Step T3 (Variant D0 message contract).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SfoSagaT3Reply(
        String sagaId,
        String eventId,
        String step,
        String aircraftRegistration,
        String result,
        String reason,
        Instant occurredAt
) {
}
