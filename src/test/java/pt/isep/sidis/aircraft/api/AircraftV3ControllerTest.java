package pt.isep.sidis.aircraft.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import pt.isep.sidis.aircraft.cqrs.commands.RegisterAircraftCommand;
import pt.isep.sidis.aircraft.cqrs.commands.UpdateAircraftStatusCommand;
import pt.isep.sidis.aircraft.cqrs.handlers.AircraftCommandHandler;
import pt.isep.sidis.aircraft.eventsourcing.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"aircraft.db.name=aircraft_v3_controller_test", "aircraft.bootstrap.enabled=true"})
@AutoConfigureMockMvc
class AircraftV3ControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AircraftCommandHandler commandHandler;

    @Autowired
    private AircraftEventStore eventStore;

    @Autowired
    private AircraftReadViewRepository readViewRepository;

    @Test
    void shouldRequireAuthenticationOnV3Endpoints() throws Exception {
        mockMvc.perform(get("/api/v3/aircraft/CS-TPA/state"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v3/aircraft/CS-TPA/events"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(username = "auditor.user", roles = "AUDITOR")
    void auditorShouldQueryBootstrappedReadModelAndEventHistory() throws Exception {
        mockMvc.perform(get("/api/v3/aircraft/CS-TPA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationNumber").value("CS-TPA"))
                .andExpect(jsonPath("$.modelName").value("A320neo"))
                .andExpect(jsonPath("$.certificationCategory").value("CAT_C"))
                .andExpect(jsonPath("$.minRunwayLengthMeters").value(2100));

        mockMvc.perform(get("/api/v3/aircraft/CS-TPC/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("AircraftRegistered"))
                .andExpect(jsonPath("$[1].eventType").value("MaintenanceRecorded"))
                .andExpect(jsonPath("$[2].eventType").value("AircraftReturnedToService"));
    }

    @Test
    @WithMockUser(username = "planner.john", roles = "FLIGHT_PLANNER")
    void shouldReturnTemporalStateAtPastInstantAndCurrentState() throws Exception {
        String reg = "CS-V3T";
        Instant t1 = Instant.now().minus(3, ChronoUnit.HOURS);
        Instant t2 = Instant.now().minus(1, ChronoUnit.HOURS);

        eventStore.appendEvent(reg, 0L, AircraftEventTypes.AIRCRAFT_REGISTERED,
                Map.of("registrationNumber", reg, "modelName", "A320neo", "status", "AVAILABLE"),
                "c1", t1);
        eventStore.appendEvent(reg, 1L, AircraftEventTypes.AIRCRAFT_GROUNDED,
                Map.of("previousStatus", "AVAILABLE", "newStatus", "INACTIVE"),
                "c2", t2);

        Instant queryAt = t1.plus(30, ChronoUnit.MINUTES);
        mockMvc.perform(get("/api/v3/aircraft/" + reg + "/state")
                        .param("at", queryAt.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registrationNumber").value(reg))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.lastModifiedBy").value("planner.john"));

        mockMvc.perform(get("/api/v3/aircraft/" + reg + "/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INACTIVE"))
                .andExpect(jsonPath("$.version").value(2));

        mockMvc.perform(get("/api/v3/aircraft/" + reg + "/state")
                        .param("at", "not-a-timestamp"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(username = "admin.maria", roles = "ADMIN")
    void shouldPersistCommandsInEventStoreAndRebuildReadProjectionFromScratch() throws Exception {
        String reg = "CS-RBL";
        commandHandler.handle(new RegisterAircraftCommand(reg, "SN-RBL-1", "A350"));
        commandHandler.handle(new UpdateAircraftStatusCommand(reg, "IN_FLIGHT"));

        assertThat(readViewRepository.findById(reg)).isPresent();
        assertThat(readViewRepository.findById(reg).get().getStreamVersion()).isEqualTo(2L);

        // Wipe the CQRS read model table completely and rebuild from stored events
        readViewRepository.deleteAllInBatch();
        assertThat(readViewRepository.findById(reg)).isEmpty();

        mockMvc.perform(post("/api/v3/aircraft/projections/rebuild"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REBUILT"));

        assertThat(readViewRepository.findById(reg)).isPresent();
        assertThat(readViewRepository.findById(reg).get().getStatus().name()).isEqualTo("IN_FLIGHT");
        assertThat(readViewRepository.findById(reg).get().getCertificationCategory()).isEqualTo("CAT_E");
        assertThat(readViewRepository.findById(reg).get().getMinRunwayLengthMeters()).isEqualTo(2800);
    }

    @Test
    @WithMockUser(username = "auditor.user", roles = "AUDITOR")
    void shouldExposeReadModelStatusAndCqrsProvenanceHeaders() throws Exception {
        mockMvc.perform(get("/api/v3/aircraft/read-model/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("DISABLED"))
                .andExpect(jsonPath("$.collections[0]").value("aircraft_views"))
                .andExpect(jsonPath("$.collections[1]").value("maintenance_views"));

        mockMvc.perform(get("/api/v3/aircraft/CS-TPA"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Read-Side", "write-side"))
                .andExpect(header().string("X-Read-Model", "DISABLED"));
    }
}
