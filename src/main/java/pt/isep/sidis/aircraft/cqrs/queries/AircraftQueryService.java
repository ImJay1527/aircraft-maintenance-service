package pt.isep.sidis.aircraft.cqrs.queries;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import pt.isep.sidis.aircraft.eventsourcing.AircraftProjectionService;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;
import pt.isep.sidis.aircraft.readmodel.AircraftReadModel;
import pt.isep.sidis.aircraft.readmodel.ReadModelUnavailableException;

import java.util.List;
import java.util.Optional;

/**
 * CQRS Query Side for Aircraft views.
 * Answers from the dedicated MongoDB read model when READY, and transparently falls back
 * to the PostgreSQL event-sourced projection table when the read DB is disabled, building, or stale.
 */
@Service
public class AircraftQueryService {

    private static final Logger log = LoggerFactory.getLogger(AircraftQueryService.class);

    private final AircraftReadModel readModel;
    private final AircraftProjectionService projectionService;

    public AircraftQueryService(AircraftReadModel readModel,
                                AircraftProjectionService projectionService) {
        this.readModel = readModel;
        this.projectionService = projectionService;
    }

    public QueryResult<List<AircraftReadView>> listAll() {
        if (readModel.isReady()) {
            try {
                return QueryResult.fromReadModel(readModel.findAllAircraft(), readModel.state());
            } catch (ReadModelUnavailableException e) {
                log.debug("Falling back to write-side projection for listAll: {}", e.getMessage());
            }
        }
        return QueryResult.fromWriteSide(projectionService.findAllReadViews(), readModel.state());
    }

    public QueryResult<AircraftReadView> getByRegistration(String registrationNumber) {
        if (readModel.isReady()) {
            try {
                Optional<AircraftReadView> found = readModel.findAircraft(registrationNumber);
                if (found.isPresent()) {
                    return QueryResult.fromReadModel(found.get(), readModel.state());
                }
            } catch (ReadModelUnavailableException e) {
                log.debug("Falling back to write-side projection for {}: {}", registrationNumber, e.getMessage());
            }
        }
        return QueryResult.fromWriteSide(projectionService.findReadView(registrationNumber), readModel.state());
    }
}
