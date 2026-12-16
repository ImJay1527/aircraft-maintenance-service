package pt.isep.sidis.aircraft.eventsourcing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraft.common.exceptions.ResourceNotFoundException;
import pt.isep.sidis.aircraft.domain.Aircraft;
import pt.isep.sidis.aircraft.domain.AircraftModel;
import pt.isep.sidis.aircraft.domain.AircraftStatus;
import pt.isep.sidis.aircraft.readmodel.AircraftReadModel;
import pt.isep.sidis.aircraft.readmodel.MaintenanceReadView;
import pt.isep.sidis.aircraft.readmodel.ReadModelProjectionListener.AircraftProjectedEvent;
import pt.isep.sidis.aircraft.repositories.AircraftModelRepository;
import pt.isep.sidis.aircraft.repositories.AircraftRepository;
import pt.isep.sidis.aircraft.repositories.MaintenanceRecordRepository;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feeds CQRS read models (aircraft_read_views and legacy aircrafts projection table)
 * strictly from the Aircraft Event Store, and supports full rebuild from scratch by replaying all events.
 */
@Service
public class AircraftProjectionService {

    private static final Logger logger = LoggerFactory.getLogger(AircraftProjectionService.class);

    private final AircraftEventStore eventStore;
    private final AircraftReadViewRepository readViewRepository;
    private final AircraftRepository aircraftRepository;
    private final AircraftModelRepository modelRepository;
    private final MaintenanceRecordRepository maintenanceRecordRepository;
    private final AircraftReadModel readModel;
    private final ApplicationEventPublisher applicationEventPublisher;

    public AircraftProjectionService(AircraftEventStore eventStore,
                                     AircraftReadViewRepository readViewRepository,
                                     AircraftRepository aircraftRepository,
                                     AircraftModelRepository modelRepository,
                                     MaintenanceRecordRepository maintenanceRecordRepository,
                                     AircraftReadModel readModel,
                                     ApplicationEventPublisher applicationEventPublisher) {
        this.eventStore = eventStore;
        this.readViewRepository = readViewRepository;
        this.aircraftRepository = aircraftRepository;
        this.modelRepository = modelRepository;
        this.maintenanceRecordRepository = maintenanceRecordRepository;
        this.readModel = readModel;
        this.applicationEventPublisher = applicationEventPublisher;
    }

    @Transactional
    public Aircraft syncFromEventStore(String registrationNumber) {
        String reg = registrationNumber.trim().toUpperCase();
        AircraftState state = eventStore.loadState(reg);
        return projectState(state);
    }

    @Transactional
    public long ensureEventStreamInitialized(String registrationNumber) {
        String reg = registrationNumber.trim().toUpperCase();
        long currentVersion = eventStore.currentVersion(reg);
        if (currentVersion > 0) {
            return currentVersion;
        }
        return aircraftRepository.findByRegistrationNumber(reg)
                .map(this::ensureEventStreamInitialized)
                .orElse(0L);
    }

    @Transactional
    public long ensureEventStreamInitialized(Aircraft aircraft) {
        String reg = aircraft.getRegistrationNumber().trim().toUpperCase();
        long currentVersion = eventStore.currentVersion(reg);
        if (currentVersion > 0) {
            return currentVersion;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("registrationNumber", reg);
        payload.put("modelName", aircraft.getModel() != null ? aircraft.getModel().getName() : "A320neo");
        payload.put("manufacturingDate", aircraft.getManufacturingDate() != null ? aircraft.getManufacturingDate().toString() : LocalDate.now().toString());
        payload.put("status", aircraft.getStatus() != null ? aircraft.getStatus().name() : AircraftStatus.AVAILABLE.name());
        payload.put("activeConfigurationName", aircraft.getActiveConfigurationName());
        payload.put("activeCapacity", aircraft.getActiveCapacity());
        payload.put("initialFlightHours", aircraft.getTotalFlightHours());

        StoredAircraftEvent initial = eventStore.appendEvent(reg, 0L, AircraftEventTypes.AIRCRAFT_REGISTERED, payload, "legacy-init");
        return initial.getVersion();
    }

    @Transactional
    public int rebuildAllFromScratch() {
        readViewRepository.deleteAllInBatch();
        readViewRepository.flush();

        List<String> streams = eventStore.listAllStreamIds();
        int rebuiltCount = 0;
        for (String streamId : streams) {
            AircraftState state = eventStore.replayAllFromScratch(streamId);
            projectStateForce(state);
            rebuiltCount++;
        }
        logger.info("Rebuilt {} aircraft CQRS read projections from scratch by replaying all stored events", rebuiltCount);

        if (readModel.state() != pt.isep.sidis.aircraft.readmodel.ReadModelState.DISABLED) {
            List<AircraftReadView> aircraftViews = readViewRepository.findAll();
            List<MaintenanceReadView> maintenanceViews = maintenanceRecordRepository.findAll()
                    .stream()
                    .map(MaintenanceReadView::from)
                    .toList();
            readModel.replaceAll(aircraftViews, maintenanceViews);
        }
        return rebuiltCount;
    }

    @Transactional(readOnly = true)
    public List<AircraftReadView> findAllReadViews() {
        return readViewRepository.findAll();
    }

    @Transactional(readOnly = true)
    public AircraftReadView findReadView(String registrationNumber) {
        String reg = registrationNumber.trim().toUpperCase();
        return readViewRepository.findById(reg)
                .orElseThrow(() -> new ResourceNotFoundException("Aircraft not found in read projection: " + reg));
    }

    private Aircraft projectState(AircraftState state) {
        Optional<AircraftReadView> existingView = readViewRepository.findById(state.getRegistrationNumber());
        if (existingView.isEmpty() || existingView.get().getStreamVersion() <= state.getVersion()) {
            saveReadView(state, existingView.orElse(null));
        }
        return syncLegacyAircraftTable(state);
    }

    private Aircraft projectStateForce(AircraftState state) {
        saveReadView(state, readViewRepository.findById(state.getRegistrationNumber()).orElse(null));
        return syncLegacyAircraftTable(state);
    }

    private void saveReadView(AircraftState state, AircraftReadView existing) {
        AircraftModel model = state.getModelName() != null
                ? modelRepository.findByName(state.getModelName()).orElse(null)
                : null;
        String certCat = model != null ? model.getCertificationCategory() : "CAT_C";
        int minRunway = model != null ? model.getMinRunwayLengthMeters() : 2100;

        AircraftReadView view = existing != null ? existing : new AircraftReadView();
        view.setRegistrationNumber(state.getRegistrationNumber());
        view.setModelName(state.getModelName() != null ? state.getModelName() : "A320neo");
        view.setCertificationCategory(certCat);
        view.setMinRunwayLengthMeters(minRunway);
        view.setManufacturingDate(state.getManufacturingDate() != null ? state.getManufacturingDate() : LocalDate.now());
        view.setStatus(state.getStatus() != null ? state.getStatus() : AircraftStatus.AVAILABLE);
        view.setActiveConfigurationName(state.getActiveConfigurationName());
        view.setActiveCapacity(state.getActiveCapacity());
        view.setTotalFlightHours(state.getTotalFlightHours());
        view.setNumberOfAssignments(state.getNumberOfAssignments());
        view.setStreamVersion(state.getVersion());
        view.setLastModifiedAt(state.getLastModifiedAt());
        view.setLastModifiedBy(state.getLastModifiedBy());
        AircraftReadView savedView = readViewRepository.save(view);
        applicationEventPublisher.publishEvent(new AircraftProjectedEvent(savedView));
    }

    private Aircraft syncLegacyAircraftTable(AircraftState state) {
        Aircraft aircraft = aircraftRepository.findByRegistrationNumber(state.getRegistrationNumber())
                .orElseGet(() -> {
                    AircraftModel model = modelRepository.findByName(state.getModelName())
                            .orElseThrow(() -> new ResourceNotFoundException("AircraftModel not found: " + state.getModelName()));
                    return new Aircraft(
                            state.getRegistrationNumber(),
                            model,
                            state.getManufacturingDate() != null ? state.getManufacturingDate() : LocalDate.now(),
                            state.getStatus() != null ? state.getStatus() : AircraftStatus.AVAILABLE,
                            state.getActiveConfigurationName(),
                            state.getActiveCapacity()
                    );
                });

        aircraft.setStatus(state.getStatus() != null ? state.getStatus() : AircraftStatus.AVAILABLE);
        aircraft.setTotalFlightHours(state.getTotalFlightHours());
        aircraft.setNumberOfAssignments(state.getNumberOfAssignments());
        aircraft.setActiveConfigurationName(state.getActiveConfigurationName());
        aircraft.setActiveCapacity(state.getActiveCapacity());
        return aircraftRepository.save(aircraft);
    }
}
