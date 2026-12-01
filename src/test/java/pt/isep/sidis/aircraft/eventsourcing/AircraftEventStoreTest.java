package pt.isep.sidis.aircraft.eventsourcing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import pt.isep.sidis.aircraft.common.exceptions.ConcurrencyConflictException;
import pt.isep.sidis.aircraft.common.exceptions.ResourceNotFoundException;
import pt.isep.sidis.aircraft.domain.AircraftStatus;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {"aircraft.db.name=event_store_test", "aircraft.bootstrap.enabled=false"})
class AircraftEventStoreTest {

    @Autowired
    private AircraftEventStore eventStore;

    @Autowired
    private AircraftSnapshotRepository snapshotRepository;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldAppendEventsRecordPrincipalAndRejectStaleExpectedVersion() {
        String reg = "CS-ES1";
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "planner.ana", "n/a", List.of(new SimpleGrantedAuthority("ROLE_FLIGHT_PLANNER"))
                )
        );

        StoredAircraftEvent e1 = eventStore.appendEvent(
                reg, 0L, AircraftEventTypes.AIRCRAFT_REGISTERED,
                Map.of(
                        "registrationNumber", reg,
                        "modelName", "A320neo",
                        "manufacturingDate", "2024-01-15",
                        "status", "AVAILABLE",
                        "activeCapacity", 160
                ),
                "corr-1"
        );

        assertThat(e1.getVersion()).isEqualTo(1L);
        assertThat(e1.getSchemaVersion()).isEqualTo(1);
        assertThat(e1.getCausedBy()).isEqualTo("planner.ana");

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "engineer.carlos", "n/a", List.of(new SimpleGrantedAuthority("ROLE_MAINTENANCE_ENGINEER"))
                )
        );

        StoredAircraftEvent e2 = eventStore.appendEvent(
                reg, 1L, AircraftEventTypes.MAINTENANCE_RECORDED,
                Map.of("recordId", 10L, "component", "ENGINE"),
                "corr-2"
        );
        assertThat(e2.getVersion()).isEqualTo(2L);
        assertThat(e2.getCausedBy()).isEqualTo("engineer.carlos");

        // Stale expectedVersion (1 instead of 2) must fail with ConcurrencyConflictException
        assertThatThrownBy(() -> eventStore.appendEvent(
                reg, 1L, AircraftEventTypes.AIRCRAFT_RETURNED_TO_SERVICE,
                Map.of(), "corr-stale"
        )).isInstanceOf(ConcurrencyConflictException.class);

        AircraftState state = eventStore.loadState(reg);
        assertThat(state.getVersion()).isEqualTo(2L);
        assertThat(state.getStatus()).isEqualTo(AircraftStatus.UNDER_MAINTENANCE);
        assertThat(state.getLastModifiedBy()).isEqualTo("engineer.carlos");
    }

    @Test
    void shouldStoreSnapshotEverySixEventsAndReplayOnlyDelta() {
        String reg = "CS-ES2";
        assertThat(eventStore.getSnapshotInterval()).isEqualTo(6);

        // Event 1: Register
        eventStore.appendEvent(reg, 0L, AircraftEventTypes.AIRCRAFT_REGISTERED,
                Map.of("registrationNumber", reg, "modelName", "A320neo", "status", "AVAILABLE"), null);

        // Events 2..5: 4 flights of 2.0h each -> no snapshot yet
        for (long v = 1L; v <= 4L; v++) {
            eventStore.appendEvent(reg, v, AircraftEventTypes.FLIGHT_HOURS_RECORDED,
                    Map.of("hoursAdded", 2.0, "newStatus", "AVAILABLE"), null);
        }
        assertThat(snapshotRepository.findById(reg)).isEmpty();

        // Event 6: triggers automatic snapshot (Group 8: N = 6)
        eventStore.appendEvent(reg, 5L, AircraftEventTypes.FLIGHT_HOURS_RECORDED,
                Map.of("hoursAdded", 2.0, "newStatus", "AVAILABLE"), null);
        assertThat(snapshotRepository.findById(reg))
                .isPresent()
                .get()
                .extracting(AircraftSnapshot::getVersion)
                .isEqualTo(6L);

        // Event 7: after snapshot
        eventStore.appendEvent(reg, 6L, AircraftEventTypes.FLIGHT_HOURS_RECORDED,
                Map.of("hoursAdded", 3.5, "newStatus", "IN_FLIGHT"), null);

        AircraftEventStore.LoadedStream loaded = eventStore.loadStateWithStats(reg);
        assertThat(loaded.usedSnapshot()).isTrue();
        assertThat(loaded.snapshotVersion()).isEqualTo(6L);
        assertThat(loaded.deltaEventsReplayed()).isEqualTo(1);
        assertThat(loaded.state().getVersion()).isEqualTo(7L);
        assertThat(loaded.state().getTotalFlightHours()).isEqualTo(13.5);
        assertThat(loaded.state().getStatus()).isEqualTo(AircraftStatus.IN_FLIGHT);
    }

    @Test
    void shouldReconstructPastStateForTemporalQueries() {
        String reg = "CS-ES3";
        Instant t1 = Instant.parse("2026-11-01T10:00:00Z");
        Instant t2 = Instant.parse("2026-11-01T12:00:00Z");
        Instant t3 = Instant.parse("2026-11-01T14:00:00Z");

        eventStore.appendEvent(reg, 0L, AircraftEventTypes.AIRCRAFT_REGISTERED,
                Map.of("registrationNumber", reg, "modelName", "737 MAX", "status", "AVAILABLE"),
                "c1", t1);

        eventStore.appendEvent(reg, 1L, AircraftEventTypes.FLIGHT_HOURS_RECORDED,
                Map.of("hoursAdded", 4.0, "newStatus", "IN_FLIGHT"),
                "c2", t2);

        eventStore.appendEvent(reg, 2L, AircraftEventTypes.AIRCRAFT_GROUNDED,
                Map.of("reason", "Unscheduled inspection"),
                "c3", t3);

        // Before aircraft existed -> 404
        assertThatThrownBy(() -> eventStore.loadStateAt(reg, t1.minus(1, ChronoUnit.HOURS)))
                .isInstanceOf(ResourceNotFoundException.class);

        // At 11:00 -> Registered & AVAILABLE, 0h
        AircraftState at11 = eventStore.loadStateAt(reg, Instant.parse("2026-11-01T11:00:00Z"));
        assertThat(at11.getStatus()).isEqualTo(AircraftStatus.AVAILABLE);
        assertThat(at11.getTotalFlightHours()).isEqualTo(0.0);
        assertThat(at11.getVersion()).isEqualTo(1L);

        // At 12:30 -> IN_FLIGHT, 4.0h
        AircraftState at1230 = eventStore.loadStateAt(reg, Instant.parse("2026-11-01T12:30:00Z"));
        assertThat(at1230.getStatus()).isEqualTo(AircraftStatus.IN_FLIGHT);
        assertThat(at1230.getTotalFlightHours()).isEqualTo(4.0);
        assertThat(at1230.getVersion()).isEqualTo(2L);

        // At 15:00 -> UNDER_MAINTENANCE
        AircraftState at15 = eventStore.loadStateAt(reg, Instant.parse("2026-11-01T15:00:00Z"));
        assertThat(at15.getStatus()).isEqualTo(AircraftStatus.UNDER_MAINTENANCE);
        assertThat(at15.getVersion()).isEqualTo(3L);

        List<StoredAircraftEvent> stream = eventStore.listEvents(reg);
        assertThat(stream).hasSize(3);
    }
}
