package pt.isep.sidis.aircraft.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.aircraft.domain.Aircraft;
import pt.isep.sidis.aircraft.domain.AircraftModel;
import pt.isep.sidis.aircraft.domain.AircraftStatus;
import pt.isep.sidis.aircraft.domain.MaintenanceComponent;
import pt.isep.sidis.aircraft.domain.MaintenanceTemplate;
import pt.isep.sidis.aircraft.domain.TemplateType;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventStore;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventTypes;
import pt.isep.sidis.aircraft.eventsourcing.AircraftProjectionService;
import pt.isep.sidis.aircraft.repositories.AircraftModelRepository;
import pt.isep.sidis.aircraft.repositories.AircraftRepository;
import pt.isep.sidis.aircraft.repositories.MaintenanceRecordRepository;
import pt.isep.sidis.aircraft.repositories.MaintenanceTemplateRepository;
import pt.isep.sidis.aircraft.services.MaintenanceRecordService;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bootstraps initial aircraft models, aircraft instances, maintenance templates, and maintenance records.
 * Follows the service contract specified in docs/service-contracts.md,
 * allowing flight-operations-service, maintenance flows, and Postman test collections to validate real operations.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "aircraft.bootstrap.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class Bootstrapper implements CommandLineRunner {

    private static final Logger logger = LoggerFactory.getLogger(Bootstrapper.class);

    private final AircraftModelRepository modelRepository;
    private final AircraftRepository aircraftRepository;
    private final MaintenanceTemplateRepository templateRepository;
    private final MaintenanceRecordRepository recordRepository;
    private final MaintenanceRecordService recordService;
    private final pt.isep.sidis.aircraft.cluster.ClusterConfig clusterConfig;
    private final AircraftEventStore eventStore;
    private final AircraftProjectionService projectionService;

    public Bootstrapper(AircraftModelRepository modelRepository,
                        AircraftRepository aircraftRepository,
                        MaintenanceTemplateRepository templateRepository,
                        MaintenanceRecordRepository recordRepository,
                        MaintenanceRecordService recordService,
                        pt.isep.sidis.aircraft.cluster.ClusterConfig clusterConfig,
                        AircraftEventStore eventStore,
                        AircraftProjectionService projectionService) {
        this.modelRepository = modelRepository;
        this.aircraftRepository = aircraftRepository;
        this.templateRepository = templateRepository;
        this.recordRepository = recordRepository;
        this.recordService = recordService;
        this.clusterConfig = clusterConfig;
        this.eventStore = eventStore;
        this.projectionService = projectionService;
    }

    @Override
    @Transactional
    public void run(String... args) {
        bootstrapAircraftModels();
        bootstrapAircrafts();
        bootstrapMaintenanceTemplates();
        bootstrapMaintenanceRecords();
    }

    private void bootstrapAircraftModels() {
        if (modelRepository.count() == 0) {
            logger.info("Bootstrapping Aircraft Models...");
            modelRepository.save(new AircraftModel("A320neo", "Airbus", 160, 24000, 6300, 828, 2100, "CAT_C"));
            modelRepository.save(new AircraftModel("737 MAX", "Boeing", 180, 26000, 6500, 840, 2300, "CAT_C"));
            modelRepository.save(new AircraftModel("777X", "Boeing", 400, 35000, 8000, 900, 3100, "CAT_E"));
            modelRepository.save(new AircraftModel("A350", "Airbus", 350, 140000, 15000, 903, 2800, "CAT_E"));
            logger.info("Aircraft Models bootstrapped successfully.");
        }
    }

    private void bootstrapAircrafts() {
        if (aircraftRepository.count() == 0) {
            logger.info("Bootstrapping Aircrafts from service contract...");

            var optA320 = modelRepository.findByName("A320neo");
            if (optA320.isEmpty()) return;
            AircraftModel a320 = optA320.get();
            AircraftModel b737 = modelRepository.findByName("737 MAX").orElse(null);
            AircraftModel b777 = modelRepository.findByName("777X").orElse(null);
            AircraftModel a350 = modelRepository.findByName("A350").orElse(null);
            if (b737 == null || b777 == null || a350 == null) return;

            // A320neo Available
            seedAircraft("CS-TPA", a320, LocalDate.of(2024, 1, 15), AircraftStatus.AVAILABLE, 1500.0);
            seedAircraft("CS-TPC", a320, LocalDate.of(2020, 11, 5), AircraftStatus.AVAILABLE, 5000.0);
            seedAircraft("CS-TPF", a320, LocalDate.of(2019, 8, 20), AircraftStatus.AVAILABLE, 9000.0);
            seedAircraft("CS-TPH", a320, LocalDate.of(2023, 4, 18), AircraftStatus.AVAILABLE, 0.0);
            seedAircraft("CS-TPJ", a320, LocalDate.of(2024, 3, 1), AircraftStatus.AVAILABLE, 0.0);

            // 737 MAX Available
            seedAircraft("CS-TPB", b737, LocalDate.of(2023, 6, 20), AircraftStatus.AVAILABLE, 3000.0);
            seedAircraft("CS-TPG", b737, LocalDate.of(2022, 2, 14), AircraftStatus.AVAILABLE, 12000.0);
            seedAircraft("CS-TPI", b737, LocalDate.of(2021, 9, 9), AircraftStatus.AVAILABLE, 0.0);

            // 777X Available
            seedAircraft("CS-TPD", b777, LocalDate.of(2022, 5, 10), AircraftStatus.AVAILABLE, 8000.0);

            // A350 In-flight
            seedAircraft("CS-TPE", a350, LocalDate.of(2021, 3, 10), AircraftStatus.IN_FLIGHT, 6000.0);

            // A320neo Under maintenance (transitioned in bootstrapMaintenanceRecords)
            seedAircraft("CS-TPM", a320, LocalDate.of(2020, 5, 12), AircraftStatus.AVAILABLE, 0.0);

            // In Assignment 1/2 per-instance sharded mode (explicit instance1/2/3), partition CS-TPY/TPX/TPZ
            // to demonstrate P2P forwarding. In k3s / shared-DB mode (random pod names), always seed all three
            // deterministically so the full fleet is guaranteed regardless of pod name characters.
            String self = clusterConfig.getSelfName();
            if ("instance1".equalsIgnoreCase(self)) {
                seedAircraft("CS-TPY", b737, LocalDate.of(2023, 7, 10), AircraftStatus.AVAILABLE, 1800.0);
            } else if ("instance2".equalsIgnoreCase(self)) {
                seedAircraft("CS-TPX", a320, LocalDate.of(2022, 10, 1), AircraftStatus.AVAILABLE, 2500.0);
            } else if ("instance3".equalsIgnoreCase(self)) {
                seedAircraft("CS-TPZ", a350, LocalDate.of(2023, 9, 15), AircraftStatus.AVAILABLE, 1200.0);
            } else {
                seedAircraft("CS-TPY", b737, LocalDate.of(2023, 7, 10), AircraftStatus.AVAILABLE, 1800.0);
                seedAircraft("CS-TPX", a320, LocalDate.of(2022, 10, 1), AircraftStatus.AVAILABLE, 2500.0);
                seedAircraft("CS-TPZ", a350, LocalDate.of(2023, 9, 15), AircraftStatus.AVAILABLE, 1200.0);
            }

            logger.info("Aircrafts bootstrapped successfully for [{}]", clusterConfig.getSelfName());
        }
    }

    private void seedAircraft(String reg, AircraftModel model, LocalDate mfgDate, AircraftStatus status, double initialHours) {
        if (eventStore.currentVersion(reg) == 0) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("registrationNumber", reg);
            payload.put("modelName", model.getName());
            payload.put("manufacturingDate", mfgDate.toString());
            payload.put("status", status.name());
            payload.put("activeConfigurationName", "Economy");
            payload.put("activeCapacity", model.getSeatingCapacity());
            payload.put("initialFlightHours", initialHours);
            eventStore.appendEvent(reg, 0L, AircraftEventTypes.AIRCRAFT_REGISTERED, payload, "bootstrap");
        }
        projectionService.syncFromEventStore(reg);
    }

    private void bootstrapMaintenanceTemplates() {
        if (templateRepository.count() == 0) {
            logger.info("Bootstrapping Maintenance Templates...");
            AircraftModel a320 = modelRepository.findByName("A320neo").orElseThrow();
            AircraftModel b737 = modelRepository.findByName("737 MAX").orElseThrow();
            AircraftModel b777 = modelRepository.findByName("777X").orElseThrow();
            AircraftModel a350 = modelRepository.findByName("A350").orElseThrow();

            templateRepository.save(new MaintenanceTemplate(
                    "A-Check Routine Inspection",
                    TemplateType.INSPECTION,
                    8.0,
                    List.of(a320, b737),
                    List.of(
                            "Visual inspection of fuselage and wings",
                            "Check tyre pressure and brake wear",
                            "Inspect cabin emergency equipment",
                            "Verify navigation lights operation"
                    )
            ));

            templateRepository.save(new MaintenanceTemplate(
                    "C-Check Scheduled Maintenance",
                    TemplateType.SCHEDULED_MAINTENANCE,
                    72.0,
                    List.of(a320, b737, b777, a350),
                    List.of(
                            "Detailed structural inspection",
                            "Lubrication of moving components",
                            "Hydraulic system pressure test",
                            "Avionics software update check",
                            "Cabin interior deep cleaning"
                    )
            ));

            templateRepository.save(new MaintenanceTemplate(
                    "Engine Overhaul",
                    TemplateType.OVERHAUL,
                    160.0,
                    List.of(b777, a350, b737),
                    List.of(
                            "Full engine disassembly",
                            "Turbine blade inspection and replacement",
                            "Combustion chamber inspection",
                            "Reassembly and test-bench run",
                            "Final certification test flight"
                    )
            ));

            templateRepository.save(new MaintenanceTemplate(
                    "Cabin WiFi Retrofit",
                    TemplateType.MODIFICATION,
                    24.0,
                    List.of(a320, b737),
                    List.of(
                            "Install satellite antenna housing",
                            "Route cabin network cabling",
                            "Install and configure WiFi access points",
                            "Functional connectivity test"
                    )
            ));
            logger.info("Maintenance Templates bootstrapped successfully.");
        }
    }

    private void bootstrapMaintenanceRecords() {
        if (recordRepository.count() == 0) {
            logger.info("Bootstrapping Maintenance Records...");
            var optACheck = templateRepository.findByTemplateName("A-Check Routine Inspection");
            var optCCheck = templateRepository.findByTemplateName("C-Check Scheduled Maintenance");
            if (optACheck.isEmpty() || optCCheck.isEmpty()) return;
            Long aCheckId = optACheck.get().getId();
            Long cCheckId = optCCheck.get().getId();

            // Completed maintenance record on CS-TPC
            long tpcVer = projectionService.ensureEventStreamInitialized("CS-TPC");
            var rec1 = recordService.createRecord("CS-TPC", aCheckId, "Routine A-Check before flight rotation",
                    LocalDate.now().minusDays(30), null, MaintenanceComponent.AIRFRAME, 1200.0);
            if (rec1 == null) return;
            eventStore.appendEvent("CS-TPC", tpcVer, AircraftEventTypes.MAINTENANCE_RECORDED,
                    Map.of("recordId", rec1.getId(), "component", MaintenanceComponent.AIRFRAME.name()), "bootstrap-maint-1");
            rec1 = recordService.startRecord(rec1.getId(), rec1.getVersion());
            if (rec1 == null) return;
            recordService.completeRecord(rec1.getId(), rec1.getVersion(), "All inspection items passed.", 7.5, 1150.0);
            eventStore.appendEvent("CS-TPC", tpcVer + 1, AircraftEventTypes.AIRCRAFT_RETURNED_TO_SERVICE,
                    Map.of("recordId", rec1.getId(), "actualHours", 7.5, "actualCost", 1150.0), "bootstrap-maint-1");
            projectionService.syncFromEventStore("CS-TPC");

            // In-progress maintenance record on CS-TPM -> transitions CS-TPM to UNDER_MAINTENANCE
            long tpmVer = projectionService.ensureEventStreamInitialized("CS-TPM");
            var rec2 = recordService.createRecord("CS-TPM", cCheckId, "Scheduled C-Check in progress",
                    LocalDate.now().minusDays(2), null, MaintenanceComponent.AIRFRAME, 8500.0);
            if (rec2 == null) return;
            eventStore.appendEvent("CS-TPM", tpmVer, AircraftEventTypes.MAINTENANCE_RECORDED,
                    Map.of("recordId", rec2.getId(), "component", MaintenanceComponent.AIRFRAME.name()), "bootstrap-maint-2");
            recordService.startRecord(rec2.getId(), rec2.getVersion());
            projectionService.syncFromEventStore("CS-TPM");

            logger.info("Maintenance Records bootstrapped successfully.");
        }
    }
}
