package pt.isep.sidis.aircraft.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import pt.isep.sidis.aircraft.api.dto.AircraftStateResponseDTO;
import pt.isep.sidis.aircraft.api.dto.StoredAircraftEventDTO;
import pt.isep.sidis.aircraft.cqrs.queries.AircraftQueryService;
import pt.isep.sidis.aircraft.eventsourcing.*;
import pt.isep.sidis.aircraft.readmodel.AircraftReadModel;
import pt.isep.sidis.aircraft.readmodel.MongoAircraftReadModel;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Assignment 3 (v3) REST API for Event-Sourced Aircraft State, Temporal Queries,
 * Audit Event Stream Inspection, and CQRS Read-Model Projections.
 */
@RestController
@RequestMapping("/api/v3/aircraft")
@Tag(name = "Aircraft Event Sourcing (v3)", description = "Temporal queries, event audit log, and CQRS projection endpoints")
public class AircraftV3Controller {

    private final AircraftEventStore eventStore;
    private final AircraftProjectionService projectionService;
    private final AircraftQueryService queryService;
    private final AircraftReadModel readModel;

    public AircraftV3Controller(AircraftEventStore eventStore,
                                AircraftProjectionService projectionService,
                                AircraftQueryService queryService,
                                AircraftReadModel readModel) {
        this.eventStore = eventStore;
        this.projectionService = projectionService;
        this.queryService = queryService;
        this.readModel = readModel;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'AUDITOR', 'ATCC', 'FLIGHT_PLANNER', 'AIRCRAFT_MECHANIC', 'MAINTENANCE_ENGINEER', 'MAINTENANCE_SUPERVISOR')")
    @Operation(summary = "List all aircraft from the CQRS read model (MongoDB with PostgreSQL fallback)")
    public ResponseEntity<List<AircraftReadView>> listAircraft() {
        return queryService.listAll().toOkResponse();
    }

    @GetMapping("/read-model/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'AUDITOR', 'ATCC', 'FLIGHT_PLANNER', 'AIRCRAFT_MECHANIC', 'MAINTENANCE_ENGINEER', 'MAINTENANCE_SUPERVISOR')")
    @Operation(summary = "Inspect the operational state of the CQRS Read Model")
    public ResponseEntity<Map<String, Object>> readModelStatus() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("state", readModel.state().name());
        body.put("ready", readModel.isReady());
        body.put("lastSync", readModel.lastSync() != null ? readModel.lastSync().toString() : null);
        body.put("collections", List.of(
                MongoAircraftReadModel.AIRCRAFT_COLLECTION,
                MongoAircraftReadModel.MAINTENANCE_COLLECTION,
                MongoAircraftReadModel.AIRCRAFT_STATS_COLLECTION,
                MongoAircraftReadModel.MODEL_STATS_COLLECTION
        ));
        return ResponseEntity.ok(body);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'AUDITOR', 'ATCC', 'FLIGHT_PLANNER', 'AIRCRAFT_MECHANIC', 'MAINTENANCE_ENGINEER', 'MAINTENANCE_SUPERVISOR')")
    @Operation(summary = "Get current aircraft view from the CQRS read model (MongoDB with PostgreSQL fallback)")
    public ResponseEntity<AircraftReadView> getAircraft(@PathVariable String id) {
        return queryService.getByRegistration(id).toOkResponse();
    }

    @GetMapping("/{id}/state")
    @PreAuthorize("hasAnyRole('ADMIN', 'AUDITOR', 'ATCC', 'FLIGHT_PLANNER', 'AIRCRAFT_MECHANIC', 'MAINTENANCE_ENGINEER', 'MAINTENANCE_SUPERVISOR')")
    @Operation(summary = "Temporal query: reconstruct aircraft state at a given ISO-8601 instant")
    public ResponseEntity<AircraftStateResponseDTO> getStateAt(
            @PathVariable String id,
            @RequestParam(name = "at", required = false) String atParam) {

        if (atParam == null || atParam.isBlank()) {
            AircraftState current = eventStore.loadState(id);
            return ResponseEntity.ok(AircraftStateResponseDTO.fromState(current, Instant.now()));
        }

        Instant targetInstant;
        try {
            targetInstant = Instant.parse(atParam.trim());
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid ISO-8601 instant for 'at': " + atParam);
        }

        AircraftState pastState = eventStore.loadStateAt(id, targetInstant);
        return ResponseEntity.ok(AircraftStateResponseDTO.fromState(pastState, targetInstant));
    }

    @GetMapping("/{id}/events")
    @PreAuthorize("hasAnyRole('ADMIN', 'AUDITOR', 'MAINTENANCE_SUPERVISOR', 'AIRCRAFT_MECHANIC', 'MAINTENANCE_ENGINEER')")
    @Operation(summary = "Audit trail: return the immutable event stream for an aircraft")
    public ResponseEntity<List<StoredAircraftEventDTO>> getEventHistory(@PathVariable String id) {
        List<StoredAircraftEventDTO> events = eventStore.listEvents(id)
                .stream()
                .map(StoredAircraftEventDTO::fromEntity)
                .toList();
        return ResponseEntity.ok(events);
    }

    @PostMapping("/projections/rebuild")
    @PreAuthorize("hasAnyRole('ADMIN', 'MAINTENANCE_SUPERVISOR')")
    @Operation(summary = "Rebuild all CQRS aircraft and maintenance read projections from scratch by replaying all events")
    public ResponseEntity<Map<String, Object>> rebuildProjections() {
        int rebuiltStreams = projectionService.rebuildAllFromScratch();
        return ResponseEntity.ok(Map.of(
                "status", "REBUILT",
                "rebuiltStreams", rebuiltStreams,
                "readModelState", readModel.state().name()
        ));
    }
}
