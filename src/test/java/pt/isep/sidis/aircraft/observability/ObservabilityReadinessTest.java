package pt.isep.sidis.aircraft.observability;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import pt.isep.sidis.aircraft.common.security.JwtUtils;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies WP2/WP5 readiness/liveness probes, Prometheus metrics exposure,
 * OpenAPI v3 documentation, and tracing/saga header propagation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability(tracing = false)
@ActiveProfiles("observability")
@TestPropertySource(properties = {
        "aircraft.db.name=obs_test_db",
        // RabbitMQ is not running in unit-test environment; override only rabbit readiness probe for isolated test
        "management.health.rabbit.enabled=false",
        "management.endpoint.health.group.readiness.include=readinessState,db"
})
class ObservabilityReadinessTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JwtUtils jwtUtils;

    @Test
    void livenessAndReadinessProbesAreAccessibleWithoutAuth() throws Exception {
        mvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void prometheusEndpointExposesJvmAndHttpMetrics() throws Exception {
        String token = jwtUtils.generateToken("auditor1", "AUDITOR");
        mvc.perform(get("/api/aircrafts/CS-TPA")
                        .header("Authorization", "Bearer " + token)
                        .header("X-Saga-Id", "saga-obs-1"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Saga-Id", "saga-obs-1"));

        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("http_server_requests_seconds")));
    }

    @Test
    void openApiV3IncludesEventSourcingEndpoints() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.version").value("3.0.0"))
                .andExpect(content().string(containsString("/api/v3/aircraft/{id}/state")));
    }
}
