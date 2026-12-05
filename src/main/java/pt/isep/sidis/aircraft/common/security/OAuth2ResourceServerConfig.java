package pt.isep.sidis.aircraft.common.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Configures local OAuth2 Resource Server JWT validation against Keycloak JWKS.
 * Enforces: signature (RS256 via JWKS), issuer, audience, and expiration.
 */
@Configuration
@ConditionalOnProperty(name = "sidis.oauth2.enabled", havingValue = "true")
public class OAuth2ResourceServerConfig {

    @Bean
    public JwtDecoder jwtDecoder(
            @Value("${sidis.oauth2.jwk-set-uri}") String jwkSetUri,
            @Value("${sidis.oauth2.issuer-uri}") String issuerUri,
            @Value("${sidis.oauth2.audience:aisafe-services}") String expectedAudience,
            @Autowired(required = false) SslBundles sslBundles,
            @Value("${sidis.tls.client-bundle:}") String clientBundleName) {

        NimbusJwtDecoder.JwkSetUriJwtDecoderBuilder builder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri);

        RestTemplate restTemplate = buildRestTemplate(sslBundles, clientBundleName);
        if (restTemplate != null) {
            builder.restOperations(restTemplate);
        }

        NimbusJwtDecoder decoder = builder.build();

        OAuth2TokenValidator<Jwt> withIssuer = JwtValidators.createDefaultWithIssuer(issuerUri);
        OAuth2TokenValidator<Jwt> withAudience = new JwtAudienceValidator(expectedAudience);
        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(withIssuer, withAudience);
        decoder.setJwtValidator(validator);
        return decoder;
    }

    private RestTemplate buildRestTemplate(SslBundles sslBundles, String clientBundleName) {
        if (sslBundles == null || clientBundleName == null || clientBundleName.isBlank()) {
            return null;
        }
        try {
            SslBundle bundle = sslBundles.getBundle(clientBundleName);
            if (bundle == null) {
                return null;
            }
            HttpClient httpClient = HttpClient.newBuilder()
                    .sslContext(bundle.createSslContext())
                    .connectTimeout(Duration.ofSeconds(3))
                    .build();
            JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
            requestFactory.setReadTimeout(Duration.ofSeconds(3));
            return new RestTemplate(requestFactory);
        } catch (Exception e) {
            return null;
        }
    }
}
