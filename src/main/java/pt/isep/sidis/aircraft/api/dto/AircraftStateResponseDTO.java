package pt.isep.sidis.aircraft.api.dto;

import pt.isep.sidis.aircraft.eventsourcing.AircraftState;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;

/**
 * Reconstructed state of an event-sourced Aircraft aggregate, used for current
 * and temporal (as-of) queries on /api/v3/aircraft/{id}/state.
 */
public record AircraftStateResponseDTO(
        String registrationNumber,
        String modelName,
        LocalDate manufacturingDate,
        String status,
        String activeConfigurationName,
        int activeCapacity,
        double totalFlightHours,
        int numberOfAssignments,
        long version,
        Instant asOf,
        Instant lastModifiedAt,
        String lastModifiedBy,
        Collection<AircraftState.ReservationWindow> activeReservations
) {
    public static AircraftStateResponseDTO fromState(AircraftState state, Instant asOf) {
        return new AircraftStateResponseDTO(
                state.getRegistrationNumber(),
                state.getModelName(),
                state.getManufacturingDate(),
                state.getStatus() != null ? state.getStatus().name() : null,
                state.getActiveConfigurationName(),
                state.getActiveCapacity(),
                state.getTotalFlightHours(),
                state.getNumberOfAssignments(),
                state.getVersion(),
                asOf,
                state.getLastModifiedAt(),
                state.getLastModifiedBy(),
                state.getActiveReservations().values()
        );
    }
}
