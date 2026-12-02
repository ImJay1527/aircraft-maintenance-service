package pt.isep.sidis.aircraft.cqrs.handlers;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraft.common.exceptions.ResourceNotFoundException;
import pt.isep.sidis.aircraft.cqrs.commands.RegisterAircraftCommand;
import pt.isep.sidis.aircraft.cqrs.commands.UpdateAircraftStatusCommand;
import pt.isep.sidis.aircraft.domain.Aircraft;
import pt.isep.sidis.aircraft.domain.AircraftModel;
import pt.isep.sidis.aircraft.domain.AircraftStatus;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventStore;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventTypes;
import pt.isep.sidis.aircraft.eventsourcing.AircraftProjectionService;
import pt.isep.sidis.aircraft.eventsourcing.AircraftState;
import pt.isep.sidis.aircraft.messaging.DomainEventPublisher;
import pt.isep.sidis.aircraft.messaging.events.AircraftCreatedEvent;
import pt.isep.sidis.aircraft.messaging.events.AircraftStatusChangedEvent;
import pt.isep.sidis.aircraft.repositories.AircraftModelRepository;
import pt.isep.sidis.aircraft.repositories.AircraftRepository;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class AircraftCommandHandler {

    private final AircraftRepository aircraftRepository;
    private final AircraftModelRepository modelRepository;
    private final DomainEventPublisher eventPublisher;
    private final AircraftEventStore eventStore;
    private final AircraftProjectionService projectionService;

    public AircraftCommandHandler(AircraftRepository aircraftRepository,
                                  AircraftModelRepository modelRepository,
                                  DomainEventPublisher eventPublisher,
                                  AircraftEventStore eventStore,
                                  AircraftProjectionService projectionService) {
        this.aircraftRepository = aircraftRepository;
        this.modelRepository = modelRepository;
        this.eventPublisher = eventPublisher;
        this.eventStore = eventStore;
        this.projectionService = projectionService;
    }

    @Transactional
    public Aircraft handle(RegisterAircraftCommand command) {
        String reg = command.registration().trim().toUpperCase();
        AircraftModel model = modelRepository.findByName(command.modelCode())
                .or(() -> {
                    try {
                        return modelRepository.findById(Long.parseLong(command.modelCode()));
                    } catch (NumberFormatException | NullPointerException e) {
                        return java.util.Optional.empty();
                    }
                })
                .orElseThrow(() -> new ResourceNotFoundException("AircraftModel not found: " + command.modelCode()));

        if (eventStore.currentVersion(reg) > 0) {
            throw new IllegalStateException("Aircraft already registered: " + reg);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("registrationNumber", reg);
        payload.put("modelName", model.getName());
        payload.put("manufacturingDate", LocalDate.now().toString());
        payload.put("status", AircraftStatus.AVAILABLE.name());
        payload.put("activeConfigurationName", "Economy");
        payload.put("activeCapacity", model.getSeatingCapacity());
        payload.put("initialFlightHours", 0.0);

        eventStore.appendEvent(reg, 0L, AircraftEventTypes.AIRCRAFT_REGISTERED, payload, command.serialNumber());
        Aircraft saved = projectionService.syncFromEventStore(reg);

        // Publish domain event to broker via Outbox
        String fullModelName = model.getManufacturer() != null && !model.getManufacturer().isBlank()
                ? model.getManufacturer() + " " + model.getName()
                : model.getName();

        eventPublisher.publishAircraftCreated(new AircraftCreatedEvent(
                saved.getRegistrationNumber(),
                command.serialNumber(),
                model.getName(),
                fullModelName,
                (double) model.getMaximumRange(),
                (double) model.getFuelCapacity(),
                model.getSeatingCapacity(),
                model.getMinRunwayLengthMeters(),
                model.getCertificationCategory()
        ));

        return saved;
    }

    @Transactional
    public Aircraft handle(UpdateAircraftStatusCommand command) {
        String reg = command.registration().trim().toUpperCase();
        Aircraft existing = aircraftRepository.findByRegistrationNumber(reg)
                .orElseThrow(() -> new ResourceNotFoundException("Aircraft not found: " + command.registration()));

        long currentVersion = projectionService.ensureEventStreamInitialized(existing);
        AircraftState state = eventStore.loadState(reg);

        String oldStatus = state.getStatus().name();
        AircraftStatus newStatus = AircraftStatus.valueOf(command.status().toUpperCase());

        String eventType;
        if (newStatus == AircraftStatus.INACTIVE) {
            eventType = AircraftEventTypes.AIRCRAFT_GROUNDED;
        } else if (newStatus == AircraftStatus.AVAILABLE
                && (state.getStatus() == AircraftStatus.UNDER_MAINTENANCE || state.getStatus() == AircraftStatus.INACTIVE)) {
            eventType = AircraftEventTypes.AIRCRAFT_RETURNED_TO_SERVICE;
        } else {
            eventType = AircraftEventTypes.AIRCRAFT_STATUS_CHANGED;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("previousStatus", oldStatus);
        payload.put("newStatus", newStatus.name());

        eventStore.appendEvent(reg, currentVersion, eventType, payload, null);
        Aircraft saved = projectionService.syncFromEventStore(reg);

        eventPublisher.publishAircraftStatusChanged(new AircraftStatusChangedEvent(
                saved.getRegistrationNumber(),
                oldStatus,
                newStatus.name(),
                saved.getTotalFlightHours()
        ));

        return saved;
    }
}
