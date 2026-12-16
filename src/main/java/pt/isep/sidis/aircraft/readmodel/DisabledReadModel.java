package pt.isep.sidis.aircraft.readmodel;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import pt.isep.sidis.aircraft.api.dto.MaintenanceCostSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceHoursSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceTurnaroundSummaryDTO;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * No-op read model used when profile "cqrs" is not active (e.g., H2 unit tests without MongoDB).
 * Query services detect state() == DISABLED and fall back cleanly to the JPA read projections / write side.
 */
@Component
@ConditionalOnProperty(name = "aisafe.read-model.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledReadModel implements AircraftReadModel {

    @Override
    public ReadModelState state() {
        return ReadModelState.DISABLED;
    }

    @Override
    public Instant lastSync() {
        return null;
    }

    @Override
    public void projectAircraft(AircraftReadView view) {
    }

    @Override
    public void projectMaintenance(MaintenanceReadView view) {
    }

    @Override
    public void replaceAll(List<AircraftReadView> aircraftViews, List<MaintenanceReadView> maintenanceViews) {
    }

    @Override
    public void markStale() {
    }

    @Override
    public Optional<AircraftReadView> findAircraft(String registrationNumber) {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<AircraftReadView> findAllAircraft() {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public Optional<MaintenanceReadView> findMaintenanceById(Long id) {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<MaintenanceReadView> findMaintenanceByAircraft(String registrationNumber) {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<MaintenanceReadView> findOngoingMaintenance() {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<MaintenanceReadView> searchMaintenance(String registrationNumber, String component, LocalDate from, LocalDate to) {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<MaintenanceHoursSummaryDTO> getTotalMaintenanceHoursPerAircraft() {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<MaintenanceCostSummaryDTO> getCostReportPerAircraft() {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<MaintenanceCostSummaryDTO> getCostReportPerAircraftModel() {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }

    @Override
    public List<MaintenanceTurnaroundSummaryDTO> getAverageTurnaroundPerAircraftModel() {
        throw new ReadModelUnavailableException("Dedicated MongoDB read model is disabled");
    }
}
