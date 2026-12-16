package pt.isep.sidis.aircraft.readmodel;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import pt.isep.sidis.aircraft.eventsourcing.AircraftReadView;

/**
 * Projects committed write-side changes into the dedicated CQRS read model immediately after
 * the PostgreSQL transaction commits (read-your-own-writes without ever projecting rolled-back state).
 */
@Component
public class ReadModelProjectionListener {

    private final AircraftReadModel readModel;

    public ReadModelProjectionListener(AircraftReadModel readModel) {
        this.readModel = readModel;
    }

    public record AircraftProjectedEvent(AircraftReadView view) {}

    public record MaintenanceProjectedEvent(MaintenanceReadView view) {}

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAircraftProjected(AircraftProjectedEvent event) {
        readModel.projectAircraft(event.view());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onMaintenanceProjected(MaintenanceProjectedEvent event) {
        readModel.projectMaintenance(event.view());
    }
}
