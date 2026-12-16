package pt.isep.sidis.aircraft.cqrs.handlers;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraft.cqrs.commands.*;
import pt.isep.sidis.aircraft.domain.AircraftStatus;
import pt.isep.sidis.aircraft.domain.MaintenanceComponent;
import pt.isep.sidis.aircraft.domain.MaintenanceRecord;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventStore;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventTypes;
import pt.isep.sidis.aircraft.eventsourcing.AircraftProjectionService;
import pt.isep.sidis.aircraft.messaging.DomainEventPublisher;
import pt.isep.sidis.aircraft.messaging.events.AircraftStatusChangedEvent;
import pt.isep.sidis.aircraft.messaging.events.MaintenanceCompletedEvent;
import pt.isep.sidis.aircraft.messaging.events.MaintenanceScheduledEvent;
import pt.isep.sidis.aircraft.readmodel.MaintenanceReadView;
import pt.isep.sidis.aircraft.readmodel.ReadModelProjectionListener.MaintenanceProjectedEvent;
import pt.isep.sidis.aircraft.services.MaintenanceRecordService;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class MaintenanceCommandHandler {

    private final MaintenanceRecordService recordService;
    private final DomainEventPublisher eventPublisher;
    private final AircraftEventStore eventStore;
    private final AircraftProjectionService projectionService;
    private final ApplicationEventPublisher applicationEventPublisher;

    public MaintenanceCommandHandler(MaintenanceRecordService recordService,
                                     DomainEventPublisher eventPublisher,
                                     AircraftEventStore eventStore,
                                     AircraftProjectionService projectionService,
                                     ApplicationEventPublisher applicationEventPublisher) {
        this.recordService = recordService;
        this.eventPublisher = eventPublisher;
        this.eventStore = eventStore;
        this.projectionService = projectionService;
        this.applicationEventPublisher = applicationEventPublisher;
    }

    @Transactional
    public MaintenanceRecord handle(ScheduleMaintenanceCommand command) {
        String reg = command.registration().toUpperCase();
        long expectedVersion = projectionService.ensureEventStreamInitialized(reg);

        MaintenanceComponent component = MaintenanceComponent.valueOf(command.component().toUpperCase());
        MaintenanceRecord record = recordService.createRecord(
                command.registration(),
                command.templateId(),
                command.description(),
                command.scheduledDate(),
                command.estimatedHours(),
                component,
                command.estimatedCost()
        );

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("recordId", record.getId());
        payload.put("templateId", command.templateId());
        payload.put("component", component.name());
        payload.put("scheduledDate", command.scheduledDate() != null ? command.scheduledDate().toString() : null);

        eventStore.appendEvent(reg, expectedVersion, AircraftEventTypes.MAINTENANCE_RECORDED, payload,
                "maintenance-" + record.getId());
        projectionService.syncFromEventStore(reg);

        eventPublisher.publishMaintenanceScheduled(new MaintenanceScheduledEvent(
                record.getId(),
                reg,
                command.templateId(),
                command.description(),
                command.scheduledDate(),
                command.estimatedHours(),
                command.component(),
                command.estimatedCost()
        ));

        eventPublisher.publishAircraftStatusChanged(new AircraftStatusChangedEvent(
                reg,
                AircraftStatus.AVAILABLE.name(),
                AircraftStatus.UNDER_MAINTENANCE.name(),
                record.getAircraft().getTotalFlightHours()
        ));

        applicationEventPublisher.publishEvent(new MaintenanceProjectedEvent(MaintenanceReadView.from(record)));
        return record;
    }

    @Transactional
    public MaintenanceRecord handle(StartMaintenanceCommand command) {
        MaintenanceRecord started = recordService.startRecord(command.recordId(), command.version());
        applicationEventPublisher.publishEvent(new MaintenanceProjectedEvent(MaintenanceReadView.from(started)));
        return started;
    }

    @Transactional
    public MaintenanceRecord handle(CompleteMaintenanceCommand command) {
        MaintenanceRecord record = recordService.completeRecord(
                command.recordId(),
                command.version(),
                command.completionDetails(),
                command.actualHours(),
                command.actualCost()
        );

        String reg = record.getAircraft().getRegistrationNumber();
        long expectedVersion = projectionService.ensureEventStreamInitialized(reg);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("recordId", record.getId());
        payload.put("actualHours", command.actualHours());
        payload.put("actualCost", command.actualCost());

        eventStore.appendEvent(reg, expectedVersion, AircraftEventTypes.AIRCRAFT_RETURNED_TO_SERVICE, payload,
                "maintenance-" + record.getId());
        projectionService.syncFromEventStore(reg);

        eventPublisher.publishMaintenanceCompleted(new MaintenanceCompletedEvent(
                record.getId(),
                reg,
                command.actualHours(),
                command.actualCost(),
                command.completionDetails()
        ));

        eventPublisher.publishAircraftStatusChanged(new AircraftStatusChangedEvent(
                reg,
                AircraftStatus.UNDER_MAINTENANCE.name(),
                AircraftStatus.AVAILABLE.name(),
                record.getAircraft().getTotalFlightHours()
        ));

        applicationEventPublisher.publishEvent(new MaintenanceProjectedEvent(MaintenanceReadView.from(record)));
        return record;
    }

    @Transactional
    public MaintenanceRecord handle(CancelMaintenanceCommand command) {
        MaintenanceRecord record = recordService.cancelRecord(
                command.recordId(),
                command.version(),
                command.cancellationReason()
        );

        String reg = record.getAircraft().getRegistrationNumber();
        long expectedVersion = projectionService.ensureEventStreamInitialized(reg);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("recordId", record.getId());
        payload.put("reason", command.cancellationReason());

        eventStore.appendEvent(reg, expectedVersion, AircraftEventTypes.AIRCRAFT_RETURNED_TO_SERVICE, payload,
                "maintenance-" + record.getId());
        projectionService.syncFromEventStore(reg);

        eventPublisher.publishAircraftStatusChanged(new AircraftStatusChangedEvent(
                reg,
                AircraftStatus.UNDER_MAINTENANCE.name(),
                AircraftStatus.AVAILABLE.name(),
                record.getAircraft().getTotalFlightHours()
        ));

        applicationEventPublisher.publishEvent(new MaintenanceProjectedEvent(MaintenanceReadView.from(record)));
        return record;
    }
}
