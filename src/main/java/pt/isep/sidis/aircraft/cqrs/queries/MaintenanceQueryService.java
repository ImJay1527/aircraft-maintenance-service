package pt.isep.sidis.aircraft.cqrs.queries;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import pt.isep.sidis.aircraft.api.MaintenanceRecordModelAssembler;
import pt.isep.sidis.aircraft.api.dto.MaintenanceCostSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceHoursSummaryDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceRecordResponseDTO;
import pt.isep.sidis.aircraft.api.dto.MaintenanceTurnaroundSummaryDTO;
import pt.isep.sidis.aircraft.domain.MaintenanceComponent;
import pt.isep.sidis.aircraft.readmodel.AircraftReadModel;
import pt.isep.sidis.aircraft.readmodel.MaintenanceReadView;
import pt.isep.sidis.aircraft.readmodel.ReadModelUnavailableException;
import pt.isep.sidis.aircraft.services.MaintenanceRecordService;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * CQRS Query Side for Maintenance records and fleet reports.
 * Serves queries and precomputed reports directly from the MongoDB read model when READY,
 * with automatic fallback to {@link MaintenanceRecordService} (PostgreSQL write side).
 */
@Service
public class MaintenanceQueryService {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceQueryService.class);

    private final AircraftReadModel readModel;
    private final MaintenanceRecordService writeSide;
    private final MaintenanceRecordModelAssembler assembler;

    public MaintenanceQueryService(AircraftReadModel readModel,
                                   MaintenanceRecordService writeSide,
                                   MaintenanceRecordModelAssembler assembler) {
        this.readModel = readModel;
        this.writeSide = writeSide;
        this.assembler = assembler;
    }

    public QueryResult<MaintenanceRecordResponseDTO> getRecordById(Long id) {
        if (readModel.isReady()) {
            try {
                Optional<MaintenanceReadView> found = readModel.findMaintenanceById(id);
                if (found.isPresent()) {
                    return QueryResult.fromReadModel(assembler.toModel(found.get()), readModel.state());
                }
            } catch (ReadModelUnavailableException e) {
                log.debug("Read model unavailable for maintenance record {}: {}", id, e.getMessage());
            }
        }
        return QueryResult.fromWriteSide(assembler.toModel(writeSide.getRecordById(id)), readModel.state());
    }

    public QueryResult<List<MaintenanceRecordResponseDTO>> getRecordsForAircraft(String registrationNumber) {
        if (readModel.isReady()) {
            try {
                if (readModel.findAircraft(registrationNumber).isPresent()) {
                    List<MaintenanceRecordResponseDTO> dtos = readModel.findMaintenanceByAircraft(registrationNumber)
                            .stream()
                            .map(assembler::toModel)
                            .toList();
                    return QueryResult.fromReadModel(dtos, readModel.state());
                }
            } catch (ReadModelUnavailableException e) {
                log.debug("Read model unavailable for aircraft {} maintenance records: {}", registrationNumber, e.getMessage());
            }
        }
        List<MaintenanceRecordResponseDTO> dtos = writeSide.getRecordsForAircraft(registrationNumber)
                .stream()
                .map(assembler::toModel)
                .toList();
        return QueryResult.fromWriteSide(dtos, readModel.state());
    }

    public QueryResult<List<MaintenanceRecordResponseDTO>> getOngoingActivities() {
        return query(
                () -> readModel.findOngoingMaintenance().stream().map(assembler::toModel).toList(),
                () -> writeSide.getOngoingActivities().stream().map(assembler::toModel).toList()
        );
    }

    public QueryResult<List<MaintenanceRecordResponseDTO>> searchRecords(
            String registrationNumber, String component, LocalDate from, LocalDate to) {
        validateSearchParams(component, from, to);
        return query(
                () -> readModel.searchMaintenance(registrationNumber, component, from, to)
                        .stream()
                        .map(assembler::toModel)
                        .toList(),
                () -> writeSide.searchRecords(registrationNumber, component, from, to)
                        .stream()
                        .map(assembler::toModel)
                        .toList()
        );
    }

    public QueryResult<List<MaintenanceHoursSummaryDTO>> getTotalMaintenanceHours() {
        return query(
                readModel::getTotalMaintenanceHoursPerAircraft,
                () -> writeSide.getTotalMaintenanceHoursPerAircraft().stream()
                        .map(MaintenanceHoursSummaryDTO::new)
                        .toList()
        );
    }

    public QueryResult<List<MaintenanceCostSummaryDTO>> getCostReportPerAircraft() {
        return query(
                readModel::getCostReportPerAircraft,
                () -> writeSide.getCostReportPerAircraft().stream()
                        .map(MaintenanceCostSummaryDTO::new)
                        .toList()
        );
    }

    public QueryResult<List<MaintenanceCostSummaryDTO>> getCostReportPerAircraftModel() {
        return query(
                readModel::getCostReportPerAircraftModel,
                () -> writeSide.getCostReportPerAircraftModel().stream()
                        .map(MaintenanceCostSummaryDTO::new)
                        .toList()
        );
    }

    public QueryResult<List<MaintenanceTurnaroundSummaryDTO>> getAverageTurnaround() {
        return query(
                readModel::getAverageTurnaroundPerAircraftModel,
                () -> writeSide.getAverageTurnaroundPerAircraftModel().stream()
                        .map(MaintenanceTurnaroundSummaryDTO::new)
                        .toList()
        );
    }

    private <T> QueryResult<T> query(Supplier<T> fromReadModel, Supplier<T> fromWriteSide) {
        if (readModel.isReady()) {
            try {
                return QueryResult.fromReadModel(fromReadModel.get(), readModel.state());
            } catch (ReadModelUnavailableException e) {
                log.debug("Falling back to write side for maintenance query: {}", e.getMessage());
            }
        }
        return QueryResult.fromWriteSide(fromWriteSide.get(), readModel.state());
    }

    private void validateSearchParams(String componentStr, LocalDate from, LocalDate to) {
        if (componentStr != null && !componentStr.isBlank()) {
            try {
                MaintenanceComponent.valueOf(componentStr.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Invalid maintenance component: '" + componentStr
                        + "'. Valid values are: ENGINE, AIRFRAME, AVIONICS, INTERIOR, EXTERIOR.");
            }
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("Start date 'from' cannot be after end date 'to'.");
        }
    }
}
