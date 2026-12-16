package pt.isep.sidis.aircraft.readmodel;

import pt.isep.sidis.aircraft.api.dto.MaintenanceCostSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceHoursSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceTurnaroundSummaryDTO;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Contract for the CQRS Read Model (implemented by MongoAircraftReadModel when profile "cqrs" is active,
 * or DisabledReadModel when running without a separate read database).
 */
public interface AircraftReadModel {

    ReadModelState state();

    Instant lastSync();

    default boolean isReady() {
        return state() == ReadModelState.READY;
    }

    // --- Projections (Write -> Read synchronization) ---

    void projectAircraft(AircraftReadView view);

    void projectMaintenance(MaintenanceReadView view);

    void replaceAll(List<AircraftReadView> aircraftViews, List<MaintenanceReadView> maintenanceViews);

    void markStale();

    // --- Aircraft Queries ---

    Optional<AircraftReadView> findAircraft(String registrationNumber);

    List<AircraftReadView> findAllAircraft();

    // --- Maintenance Queries & Reports ---

    Optional<MaintenanceReadView> findMaintenanceById(Long id);

    List<MaintenanceReadView> findMaintenanceByAircraft(String registrationNumber);

    List<MaintenanceReadView> findOngoingMaintenance();

    List<MaintenanceReadView> searchMaintenance(String registrationNumber, String component, LocalDate from, LocalDate to);

    List<MaintenanceHoursSummaryDTO> getTotalMaintenanceHoursPerAircraft();

    List<MaintenanceCostSummaryDTO> getCostReportPerAircraft();

    List<MaintenanceCostSummaryDTO> getCostReportPerAircraftModel();

    List<MaintenanceTurnaroundSummaryDTO> getAverageTurnaroundPerAircraftModel();
}
