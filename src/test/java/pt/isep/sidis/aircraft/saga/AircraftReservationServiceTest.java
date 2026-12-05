package pt.isep.sidis.aircraft.saga;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import pt.isep.sidis.aircraft.cqrs.commands.RegisterAircraftCommand;
import pt.isep.sidis.aircraft.cqrs.handlers.AircraftCommandHandler;
import pt.isep.sidis.aircraft.domain.MaintenanceComponent;
import pt.isep.sidis.aircraft.domain.MaintenanceRecord;
import pt.isep.sidis.aircraft.domain.MaintenanceTemplate;
import pt.isep.sidis.aircraft.eventsourcing.AircraftEventStore;
import pt.isep.sidis.aircraft.eventsourcing.AircraftState;
import pt.isep.sidis.aircraft.repositories.AircraftRepository;
import pt.isep.sidis.aircraft.repositories.MaintenanceRecordRepository;
import pt.isep.sidis.aircraft.repositories.MaintenanceTemplateRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {"aircraft.db.name=aircraft_reservation_test", "aircraft.bootstrap.enabled=true"})
class AircraftReservationServiceTest {

    @Autowired
    private AircraftReservationService reservationService;

    @Autowired
    private AircraftCommandHandler aircraftCommandHandler;

    @Autowired
    private AircraftEventStore eventStore;

    @Autowired
    private AircraftRepository aircraftRepository;

    @Autowired
    private MaintenanceTemplateRepository templateRepository;

    @Autowired
    private MaintenanceRecordRepository maintenanceRecordRepository;

    @Test
    void shouldEnforce38MinuteTurnaroundRuleInBothDirections() {
        String reg = "CS-TR1";
        aircraftCommandHandler.handle(new RegisterAircraftCommand(reg, "SN-TR1", "A320neo"));
        assertThat(reservationService.getMinTurnaroundMinutes()).isEqualTo(38);

        // First flight: 09:00 -> 10:00 UTC
        Instant f1Dep = Instant.parse("2026-12-10T09:00:00Z");
        Instant f1Arr = Instant.parse("2026-12-10T10:00:00Z");
        var res1 = reservationService.reserveAircraft("saga-tr-1", "evt-tr-1", reg, "TP101", f1Dep, f1Arr);
        assertThat(res1.status()).isEqualTo(AircraftReservationService.DecisionStatus.RESERVED);

        // Conflict: departs 10:37 UTC (only 37 min turnaround < 38 min) -> REJECTED
        var resTooSoonAfter = reservationService.reserveAircraft(
                "saga-tr-2", "evt-tr-2", reg, "TP102",
                Instant.parse("2026-12-10T10:37:00Z"),
                Instant.parse("2026-12-10T11:30:00Z")
        );
        assertThat(resTooSoonAfter.status()).isEqualTo(AircraftReservationService.DecisionStatus.REJECTED);
        assertThat(resTooSoonAfter.reason()).contains("38 min");

        // Exact boundary after: departs 10:38 UTC (exactly 38 min turnaround) -> RESERVED
        var resExactAfter = reservationService.reserveAircraft(
                "saga-tr-3", "evt-tr-3", reg, "TP103",
                Instant.parse("2026-12-10T10:38:00Z"),
                Instant.parse("2026-12-10T12:00:00Z")
        );
        assertThat(resExactAfter.status()).isEqualTo(AircraftReservationService.DecisionStatus.RESERVED);

        // Conflict before flight 1: arrives 08:23 UTC (only 37 min before 09:00) -> REJECTED
        var resTooCloseBefore = reservationService.reserveAircraft(
                "saga-tr-4", "evt-tr-4", reg, "TP100",
                Instant.parse("2026-12-10T07:00:00Z"),
                Instant.parse("2026-12-10T08:23:00Z")
        );
        assertThat(resTooCloseBefore.status()).isEqualTo(AircraftReservationService.DecisionStatus.REJECTED);

        // Exact boundary before flight 1: arrives 08:22 UTC (38 min before 09:00) -> RESERVED
        var resExactBefore = reservationService.reserveAircraft(
                "saga-tr-5", "evt-tr-5", reg, "TP099",
                Instant.parse("2026-12-10T07:00:00Z"),
                Instant.parse("2026-12-10T08:22:00Z")
        );
        assertThat(resExactBefore.status()).isEqualTo(AircraftReservationService.DecisionStatus.RESERVED);
    }

    @Test
    void shouldRejectWhenAircraftIsNotAirworthyOrMaintenanceIsDue() {
        // CS-TPM is bootstrapped as UNDER_MAINTENANCE
        var maintRes = reservationService.reserveAircraft(
                "saga-maint-1", "evt-maint-1", "CS-TPM", "TP200",
                Instant.parse("2026-12-12T10:00:00Z"),
                Instant.parse("2026-12-12T12:00:00Z")
        );
        assertThat(maintRes.status()).isEqualTo(AircraftReservationService.DecisionStatus.REJECTED);

        // Aircraft AVAILABLE, but latest record has nextMaintenanceDueDate = 2026-12-15
        String reg = "CS-DUE1";
        aircraftCommandHandler.handle(new RegisterAircraftCommand(reg, "SN-DUE1", "A320neo"));
        var aircraft = aircraftRepository.findByRegistrationNumber(reg).orElseThrow();
        MaintenanceTemplate template = templateRepository.findAll().get(0);
        MaintenanceRecord rec = new MaintenanceRecord(
                aircraft, template, "Completed A-check", LocalDate.of(2026, 12, 1),
                8.0, MaintenanceComponent.AIRFRAME, 1000.0
        );
        rec.startWork();
        rec.markAsCompleted("Done", 8.0, 1000.0);
        rec.scheduleNextMaintenance(LocalDate.of(2026, 12, 15), 2000.0);
        maintenanceRecordRepository.save(rec);

        // Flight on 2026-12-15 -> REJECTED because maintenance is due
        var dueRes = reservationService.reserveAircraft(
                "saga-due-1", "evt-due-1", reg, "TP201",
                Instant.parse("2026-12-15T10:00:00Z"),
                Instant.parse("2026-12-15T12:00:00Z")
        );
        assertThat(dueRes.status()).isEqualTo(AircraftReservationService.DecisionStatus.REJECTED);
        assertThat(dueRes.reason()).contains("Maintenance is due");
    }

    @Test
    void shouldBeIdempotentOnDuplicateReserveAndDuplicateCompensate() {
        String reg = "CS-IDM1";
        aircraftCommandHandler.handle(new RegisterAircraftCommand(reg, "SN-IDM1", "A320neo"));

        Instant dep = Instant.parse("2026-12-18T10:00:00Z");
        Instant arr = Instant.parse("2026-12-18T11:30:00Z");

        var r1 = reservationService.reserveAircraft("saga-idm", "evt-idm-res", reg, "TP300", dep, arr);
        var r2 = reservationService.reserveAircraft("saga-idm", "evt-idm-res", reg, "TP300", dep, arr);
        assertThat(r1.status()).isEqualTo(AircraftReservationService.DecisionStatus.RESERVED);
        assertThat(r2.status()).isEqualTo(AircraftReservationService.DecisionStatus.RESERVED);

        AircraftState afterReserve = eventStore.loadState(reg);
        assertThat(afterReserve.getNumberOfAssignments()).isEqualTo(1);
        assertThat(afterReserve.getActiveReservations()).containsKey("saga-idm");

        // Compensate twice (first releases, second is idempotent no-op)
        var c1 = reservationService.releaseReservation("saga-idm", "evt-idm-rel", reg, "T2 rejected");
        var c2 = reservationService.releaseReservation("saga-idm", "evt-idm-rel", reg, "T2 rejected");
        assertThat(c1.status()).isEqualTo(AircraftReservationService.DecisionStatus.RELEASED);
        assertThat(c2.status()).isEqualTo(AircraftReservationService.DecisionStatus.RELEASED);

        AircraftState afterRelease = eventStore.loadState(reg);
        assertThat(afterRelease.getNumberOfAssignments()).isEqualTo(0);
        assertThat(afterRelease.getActiveReservations()).isEmpty();
    }

    @Test
    void shouldNeverAllowTwoConcurrentOverlappingSagasToReserveSameAircraft() throws Exception {
        String reg = "CS-CON1";
        aircraftCommandHandler.handle(new RegisterAircraftCommand(reg, "SN-CON1", "A320neo"));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Callable<AircraftReservationService.ReservationDecision> sagaA = () -> {
            ready.countDown();
            go.await();
            return reservationService.reserveAircraft(
                    "saga-concurrent-A", "evt-conc-A", reg, "TP401",
                    Instant.parse("2026-12-20T10:00:00Z"),
                    Instant.parse("2026-12-20T12:00:00Z")
            );
        };

        Callable<AircraftReservationService.ReservationDecision> sagaB = () -> {
            ready.countDown();
            go.await();
            return reservationService.reserveAircraft(
                    "saga-concurrent-B", "evt-conc-B", reg, "TP402",
                    Instant.parse("2026-12-20T11:00:00Z"),
                    Instant.parse("2026-12-20T13:00:00Z")
            );
        };

        Future<AircraftReservationService.ReservationDecision> fA = pool.submit(sagaA);
        Future<AircraftReservationService.ReservationDecision> fB = pool.submit(sagaB);
        ready.await();
        go.countDown();

        List<AircraftReservationService.DecisionStatus> results = List.of(fA.get().status(), fB.get().status());
        pool.shutdown();

        // Exactly one RESERVED and one REJECTED
        assertThat(results).containsExactlyInAnyOrder(
                AircraftReservationService.DecisionStatus.RESERVED,
                AircraftReservationService.DecisionStatus.REJECTED
        );
        assertThat(eventStore.loadState(reg).getActiveReservations()).hasSize(1);
    }

    @Test
    void shouldAllowTwoConcurrentNonOverlappingSagasViaOptimisticRetry() throws Exception {
        String reg = "CS-CON2";
        aircraftCommandHandler.handle(new RegisterAircraftCommand(reg, "SN-CON2", "A320neo"));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Callable<AircraftReservationService.ReservationDecision> sagaA = () -> {
            ready.countDown();
            go.await();
            return reservationService.reserveAircraft(
                    "saga-ok-A", "evt-ok-A", reg, "TP501",
                    Instant.parse("2026-12-21T08:00:00Z"),
                    Instant.parse("2026-12-21T10:00:00Z")
            );
        };

        Callable<AircraftReservationService.ReservationDecision> sagaB = () -> {
            ready.countDown();
            go.await();
            return reservationService.reserveAircraft(
                    "saga-ok-B", "evt-ok-B", reg, "TP502",
                    Instant.parse("2026-12-21T10:38:00Z"),
                    Instant.parse("2026-12-21T12:30:00Z")
            );
        };

        Future<AircraftReservationService.ReservationDecision> fA = pool.submit(sagaA);
        Future<AircraftReservationService.ReservationDecision> fB = pool.submit(sagaB);
        ready.await();
        go.countDown();

        assertThat(fA.get().status()).isEqualTo(AircraftReservationService.DecisionStatus.RESERVED);
        assertThat(fB.get().status()).isEqualTo(AircraftReservationService.DecisionStatus.RESERVED);
        pool.shutdown();

        assertThat(eventStore.loadState(reg).getActiveReservations()).hasSize(2);
    }
}
