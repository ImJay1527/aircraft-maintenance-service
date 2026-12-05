package pt.isep.sidis.aircraft.saga;

import au.com.dius.pact.provider.MessageAndMetadata;
import au.com.dius.pact.provider.PactVerifyProvider;
import au.com.dius.pact.provider.junit5.MessageTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import pt.isep.sidis.aircraft.messaging.RabbitMQConfig;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

/**
 * Pact Message Provider verification test for Assignment 3 Variant D0:
 * verifies SFO Step T3 reply messages produced by aircraft-maintenance-service
 * for flight-operations-service.
 */
@Provider("aircraft-maintenance-service")
@PactFolder("pacts")
@SpringBootTest(properties = {"aircraft.db.name=pact_d0_provider_test", "aircraft.bootstrap.enabled=true"})
class SfoSagaT3PactProviderTest {

    @Autowired
    private SfoSagaT3Listener sagaListener;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setup(PactVerificationContext context) {
        context.setTarget(new MessageTestTarget());
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void verifySfoT3ReplyContracts(PactVerificationContext context) {
        context.verifyInteraction();
    }

    @PactVerifyProvider("an SFO T3 aircraft reservation RESERVED reply")
    MessageAndMetadata generateReservedReply() throws Exception {
        SfoSagaT3Command cmd = new SfoSagaT3Command(
                "saga-pact-res",
                "evt-pact-res",
                "T3",
                "ReserveAircraft",
                "CS-TPA",
                "TP901",
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z"),
                null
        );
        SfoSagaT3Reply reply = sagaListener.handleCommand(cmd, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);
        return toMessageAndMetadata(reply);
    }

    @PactVerifyProvider("an SFO T3 aircraft reservation REJECTED reply")
    MessageAndMetadata generateRejectedReply() throws Exception {
        SfoSagaT3Command cmd = new SfoSagaT3Command(
                "saga-pact-rej",
                "evt-pact-rej",
                "T3",
                "ReserveAircraft",
                "CS-TPM",
                "TP902",
                Instant.parse("2026-12-28T10:00:00Z"),
                Instant.parse("2026-12-28T12:00:00Z"),
                null
        );
        SfoSagaT3Reply reply = sagaListener.handleCommand(cmd, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND);
        return toMessageAndMetadata(reply);
    }

    @PactVerifyProvider("an SFO T3 aircraft compensation RELEASED reply")
    MessageAndMetadata generateReleasedReply() throws Exception {
        // Reserve first so ReleaseAircraft performs a real semantic-lock release
        sagaListener.handleCommand(
                new SfoSagaT3Command(
                        "saga-pact-rel",
                        "evt-pact-rel-setup",
                        "T3",
                        "ReserveAircraft",
                        "CS-TPA",
                        "TP903",
                        Instant.parse("2026-12-29T14:00:00Z"),
                        Instant.parse("2026-12-29T16:00:00Z"),
                        null
                ),
                RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMMAND
        );

        SfoSagaT3Command compensate = new SfoSagaT3Command(
                "saga-pact-rel",
                "evt-pact-rel",
                "T3",
                "ReleaseAircraft",
                "CS-TPA",
                "TP903",
                null,
                null,
                "T2 airport slot unavailable"
        );
        SfoSagaT3Reply reply = sagaListener.handleCommand(compensate, RabbitMQConfig.ROUTING_KEY_SAGA_T3_COMPENSATE);
        return toMessageAndMetadata(reply);
    }

    private MessageAndMetadata toMessageAndMetadata(SfoSagaT3Reply reply) throws Exception {
        byte[] json = objectMapper.writeValueAsString(reply).getBytes(StandardCharsets.UTF_8);
        return new MessageAndMetadata(json, Map.of(
                "contentType", "application/json",
                "step", "T3"
        ));
    }
}
