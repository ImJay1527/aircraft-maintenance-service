package pt.isep.sidis.aircraft.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ensures docs/openapi.json stays synchronized with the live Springdoc /v3/api-docs output.
 * When docs/openapi.json does not exist yet or -DupdateOpenApi=true is passed, writes the formatted spec.
 */
@SpringBootTest(properties = {"aircraft.db.name=openapi_export_test"})
@AutoConfigureMockMvc
class OpenApiContractTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void openApiJsonMatchesLiveApiDocs() throws Exception {
        String raw = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        ObjectMapper prettyMapper = objectMapper.copy()
                .enable(SerializationFeature.INDENT_OUTPUT)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        JsonNode liveNode = prettyMapper.readTree(raw);
        String formatted = prettyMapper.writeValueAsString(liveNode) + System.lineSeparator();

        Path specPath = Path.of("docs", "openapi.json");
        if (Boolean.getBoolean("updateOpenApi") || !Files.exists(specPath)) {
            Files.createDirectories(specPath.getParent());
            Files.writeString(specPath, formatted, StandardCharsets.UTF_8);
        }

        JsonNode committedNode = prettyMapper.readTree(Files.readString(specPath, StandardCharsets.UTF_8));
        assertThat(committedNode).isEqualTo(liveNode);
        assertThat(liveNode.path("openapi").asText()).startsWith("3.");
        assertThat(liveNode.path("paths").has("/api/v3/aircraft")).isTrue();
        assertThat(liveNode.path("paths").has("/internal/aircraft/{registration}")).isTrue();
    }
}
