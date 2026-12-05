package pt.isep.sidis.aircraft.security;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.web.servlet.MockMvc;
import pt.isep.sidis.aircraft.cluster.ClusterConfig;
import pt.isep.sidis.aircraft.common.security.*;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Validates OAuth2/Keycloak local JWT verification (RS256 signature, issuer, audience, expiration),
 * OAuth2 Client Credentials grant token acquisition/caching, and the Assignment 3 RBAC matrix.
 */
@SpringBootTest(properties = {"aircraft.db.name=oauth2_security_test", "aircraft.bootstrap.enabled=true"})
@AutoConfigureMockMvc
class OAuth2KeycloakSecurityTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JwtUtils jwtUtils;

    @Test
    void jwtDecoderValidatesSignatureIssuerAudienceAndExpirationLocally() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair validKp = kpg.generateKeyPair();
        KeyPair rogueKp = kpg.generateKeyPair();

        RSAKey rsaJwk = new RSAKey.Builder((RSAPublicKey) validKp.getPublic())
                .keyID("aisafe-key-1")
                .build();
        String jwksJson = new JWKSet(rsaJwk).toString();

        HttpServer jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/certs", exchange -> {
            byte[] bytes = jwksJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        jwksServer.start();

        try {
            int port = jwksServer.getAddress().getPort();
            String issuer = "https://keycloak.aisafe.local/realms/aisafe";
            JwtDecoder decoder = new OAuth2ResourceServerConfig().jwtDecoder(
                    "http://127.0.0.1:" + port + "/certs",
                    issuer,
                    "aisafe-services",
                    null,
                    ""
            );

            // 1. Valid Keycloak-style RS256 token
            String validJwt = signJwt(
                    (RSAPrivateKey) validKp.getPrivate(), "aisafe-key-1",
                    "auditor.joana", issuer, List.of("aisafe-services"),
                    Date.from(Instant.now().plusSeconds(300)),
                    Map.of("roles", List.of("AUDITOR"))
            );
            Jwt decoded = decoder.decode(validJwt);
            AbstractAuthenticationToken auth = new KeycloakJwtAuthenticationConverter().convert(decoded);
            assertThat(auth).isNotNull();
            assertThat(auth.getName()).isEqualTo("auditor.joana");
            assertThat(auth.getAuthorities())
                    .extracting(GrantedAuthority::getAuthority)
                    .containsExactly("ROLE_AUDITOR");

            // 2. Wrong audience -> rejected
            String badAud = signJwt(
                    (RSAPrivateKey) validKp.getPrivate(), "aisafe-key-1",
                    "auditor.joana", issuer, List.of("other-app"),
                    Date.from(Instant.now().plusSeconds(300)),
                    Map.of("roles", List.of("AUDITOR"))
            );
            assertThatThrownBy(() -> decoder.decode(badAud)).isInstanceOf(JwtException.class);

            // 3. Wrong issuer -> rejected
            String badIss = signJwt(
                    (RSAPrivateKey) validKp.getPrivate(), "aisafe-key-1",
                    "auditor.joana", "https://evil.example/realms/fake", List.of("aisafe-services"),
                    Date.from(Instant.now().plusSeconds(300)),
                    Map.of("roles", List.of("AUDITOR"))
            );
            assertThatThrownBy(() -> decoder.decode(badIss)).isInstanceOf(JwtException.class);

            // 4. Expired token -> rejected
            String expired = signJwt(
                    (RSAPrivateKey) validKp.getPrivate(), "aisafe-key-1",
                    "auditor.joana", issuer, List.of("aisafe-services"),
                    Date.from(Instant.now().minusSeconds(120)),
                    Map.of("roles", List.of("AUDITOR"))
            );
            assertThatThrownBy(() -> decoder.decode(expired)).isInstanceOf(JwtException.class);

            // 5. Forged signature -> rejected
            String forged = signJwt(
                    (RSAPrivateKey) rogueKp.getPrivate(), "aisafe-key-1",
                    "hacker", issuer, List.of("aisafe-services"),
                    Date.from(Instant.now().plusSeconds(300)),
                    Map.of("roles", List.of("ADMIN"))
            );
            assertThatThrownBy(() -> decoder.decode(forged)).isInstanceOf(JwtException.class);
        } finally {
            jwksServer.stop(0);
        }
    }

    @Test
    void serviceTokenProviderAcquiresAndCachesClientCredentialsToken() throws Exception {
        AtomicInteger calls = new AtomicInteger(0);
        HttpServer tokenServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        tokenServer.createContext("/token", exchange -> {
            calls.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(body).contains("grant_type=client_credentials");
            assertThat(body).contains("client_id=aircraft-maintenance-service");
            String json = "{\"access_token\":\"kc-service-token-xyz\",\"expires_in\":300,\"token_type\":\"Bearer\"}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        tokenServer.start();

        try {
            int port = tokenServer.getAddress().getPort();
            ServiceTokenProvider provider = new ServiceTokenProvider(
                    new ClusterConfig("instance1", ""),
                    jwtUtils,
                    true,
                    "http://127.0.0.1:" + port + "/token",
                    "aircraft-maintenance-service",
                    "test-client-secret",
                    null,
                    ""
            );

            assertThat(provider.getServiceBearerToken()).isEqualTo("Bearer kc-service-token-xyz");
            assertThat(provider.getServiceBearerToken()).isEqualTo("Bearer kc-service-token-xyz");
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            tokenServer.stop(0);
        }
    }

    @Test
    void assignment3RolesEnforceStrictRbacMatrix() throws Exception {
        String auditorToken = jwtUtils.generateToken("auditor.user", "AUDITOR");
        String plannerToken = jwtUtils.generateToken("planner.user", "FLIGHT_PLANNER");
        String engineerToken = jwtUtils.generateToken("engineer.user", "MAINTENANCE_ENGINEER");
        String adminToken = jwtUtils.generateToken("admin.user", "ADMIN");

        // AUDITOR: read-only access everywhere (including event history), NEVER writes
        mvc.perform(get("/api/aircrafts/CS-TPA").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v3/aircraft/CS-TPA/state").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v3/aircraft/CS-TPA/events").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/maintenance-templates").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/maintenance-records/reports/cost-per-aircraft").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isOk());

        mvc.perform(post("/api/aircrafts").header("Authorization", "Bearer " + auditorToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"registrationNumber\":\"CS-NOPE\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/aircrafts/CS-TPA/status?status=INACTIVE").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/maintenance-templates").header("Authorization", "Bearer " + auditorToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/maintenance-records").header("Authorization", "Bearer " + auditorToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v3/aircraft/projections/rebuild").header("Authorization", "Bearer " + auditorToken))
                .andExpect(status().isForbidden());

        // FLIGHT_PLANNER: can read aircraft & due alerts, cannot write aircraft/maintenance
        mvc.perform(get("/api/v3/aircraft/CS-TPA/state").header("Authorization", "Bearer " + plannerToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/maintenance-records/alerts/due-by-date").header("Authorization", "Bearer " + plannerToken))
                .andExpect(status().isOk());
        mvc.perform(post("/api/maintenance-records").header("Authorization", "Bearer " + plannerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v3/aircraft/projections/rebuild").header("Authorization", "Bearer " + plannerToken))
                .andExpect(status().isForbidden());

        // MAINTENANCE_ENGINEER: can mutate maintenance & status, cannot register fleet or rebuild projections
        mvc.perform(post("/api/maintenance-templates").header("Authorization", "Bearer " + engineerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v3/aircraft/CS-TPA/events").header("Authorization", "Bearer " + engineerToken))
                .andExpect(status().isOk());
        mvc.perform(post("/api/aircrafts").header("Authorization", "Bearer " + engineerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"registrationNumber\":\"CS-ENG\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v3/aircraft/projections/rebuild").header("Authorization", "Bearer " + engineerToken))
                .andExpect(status().isForbidden());

        // ADMIN: allowed to rebuild projections
        mvc.perform(post("/api/v3/aircraft/projections/rebuild").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    private static String signJwt(RSAPrivateKey privateKey,
                                  String kid,
                                  String preferredUsername,
                                  String issuer,
                                  List<String> audience,
                                  Date expiration,
                                  Map<String, Object> realmAccess) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject("sub-" + preferredUsername)
                .claim("preferred_username", preferredUsername)
                .issuer(issuer)
                .audience(audience)
                .issueTime(new Date())
                .expirationTime(expiration)
                .claim("realm_access", realmAccess)
                .build();

        SignedJWT signedJWT = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(kid).type(JOSEObjectType.JWT).build(),
                claims
        );
        signedJWT.sign(new RSASSASigner(privateKey));
        return signedJWT.serialize();
    }
}
