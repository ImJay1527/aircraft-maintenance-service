package pt.isep.sidis.aircraft.common.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import pt.isep.sidis.aircraft.cluster.ClusterConfig;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Provides Bearer tokens for service-to-service internal calls.
 * When OAuth2/Keycloak is enabled (sidis.oauth2.enabled=true and token-uri is configured),
 * uses the OAuth2 Client Credentials grant with in-memory token caching.
 * Falls back to local HMAC service tokens in standalone/unit-test environments.
 */
@Component
public class ServiceTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(ServiceTokenProvider.class);

    private final ClusterConfig clusterConfig;
    private final JwtUtils jwtUtils;
    private final boolean oauth2Enabled;
    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;
    private final RestClient restClient;

    private volatile String cachedToken;
    private volatile Instant tokenExpiresAt = Instant.EPOCH;

    @Autowired
    public ServiceTokenProvider(
            ClusterConfig clusterConfig,
            JwtUtils jwtUtils,
            @Value("${sidis.oauth2.enabled:false}") boolean oauth2Enabled,
            @Value("${sidis.oauth2.token-uri:}") String tokenUri,
            @Value("${sidis.oauth2.client-id:aircraft-maintenance-service}") String clientId,
            @Value("${sidis.oauth2.client-secret:}") String clientSecret,
            @Autowired(required = false) SslBundles sslBundles,
            @Value("${sidis.tls.client-bundle:}") String clientBundleName) {
        this.clusterConfig = clusterConfig;
        this.jwtUtils = jwtUtils;
        this.oauth2Enabled = oauth2Enabled;
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.restClient = buildRestClient(sslBundles, clientBundleName);
    }

    public ServiceTokenProvider(ClusterConfig clusterConfig, JwtUtils jwtUtils) {
        this(clusterConfig, jwtUtils, false, "", "", "", null, "");
    }

    public String getServiceBearerToken() {
        if (oauth2Enabled && tokenUri != null && !tokenUri.isBlank()) {
            return "Bearer " + fetchOrReuseClientCredentialsToken();
        }
        return "Bearer " + jwtUtils.generateServiceToken(clusterConfig.getSelfName());
    }

    private synchronized String fetchOrReuseClientCredentialsToken() {
        if (cachedToken != null && Instant.now().isBefore(tokenExpiresAt.minusSeconds(15))) {
            return cachedToken;
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        if (clientSecret != null && !clientSecret.isBlank()) {
            form.add("client_secret", clientSecret);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> response = restClient.post()
                .uri(tokenUri)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(Map.class);

        if (response == null || !(response.get("access_token") instanceof String token)) {
            throw new IllegalStateException("Keycloak token endpoint did not return an access_token");
        }

        long expiresIn = response.get("expires_in") instanceof Number n ? n.longValue() : 300L;
        this.cachedToken = token;
        this.tokenExpiresAt = Instant.now().plusSeconds(expiresIn);
        log.debug("Acquired new OAuth2 Client Credentials service token for client '{}', expires in {}s", clientId, expiresIn);
        return token;
    }

    private RestClient buildRestClient(SslBundles sslBundles, String clientBundleName) {
        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3));
        if (sslBundles != null && clientBundleName != null && !clientBundleName.isBlank()) {
            try {
                SslBundle bundle = sslBundles.getBundle(clientBundleName);
                if (bundle != null) {
                    clientBuilder.sslContext(bundle.createSslContext());
                }
            } catch (Exception e) {
                log.warn("Could not bind TLS client bundle '{}' to ServiceTokenProvider: {}", clientBundleName, e.getMessage());
            }
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(clientBuilder.build());
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder().requestFactory(requestFactory).build();
    }
}
