package pt.isep.sidis.aircraft.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import pt.isep.sidis.aircraft.common.security.JwtUtils;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("tls")
@TestPropertySource(properties = {
        "SSL_KEYSTORE=file:certs/aircraft.p12",
        "SSL_TRUSTSTORE=file:certs/truststore.p12",
        "aircraft.db.name=tls_test_db"
})
class TlsConfigurationIntegrationTest {

    @LocalServerPort
    private int port;

    @org.springframework.beans.factory.annotation.Value("${SSL_PASSWORD}")
    private String sslPassword;

    @Autowired(required = false)
    private SslBundles sslBundles;

    @Autowired
    private JwtUtils jwtUtils;

    @Test
    void sslBundlesLoadedWithTls13Protocols() {
        assertThat(sslBundles).isNotNull();

        SslBundle serverBundle = sslBundles.getBundle("server");
        assertThat(serverBundle).isNotNull();
        assertThat(serverBundle.getOptions().getEnabledProtocols()).contains("TLSv1.3");
        assertThat(serverBundle.getStores().getTrustStore()).isNotNull();

        SslBundle clientBundle = sslBundles.getBundle("client");
        assertThat(clientBundle).isNotNull();
        assertThat(clientBundle.getOptions().getEnabledProtocols()).contains("TLSv1.3");
        assertThat(clientBundle.getStores().getKeyStore()).isNotNull();
        assertThat(clientBundle.getStores().getTrustStore()).isNotNull();
    }

    @Test
    void httpsEndpointAnswersWhenClientTrustsDevCa() throws Exception {
        assertThat(sslBundles).isNotNull();
        SslBundle clientBundle = sslBundles.getBundle("client");

        // Construct JDK HttpClient with the AISafe Dev CA trusted via client bundle
        HttpClient client = HttpClient.newBuilder()
                .sslContext(clientBundle.createSslContext())
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://localhost:" + port + "/actuator/health"))
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("UP");
    }

    @Test
    void internalEndpointEnforcesMtlsClientCertificate() throws Exception {
        String serviceToken = "Bearer " + jwtUtils.generateServiceToken("flightops");

        // 1. With mTLS client cert (from client SslBundle) + valid SERVICE JWT -> 200 OK
        SslBundle clientBundle = sslBundles.getBundle("client");
        HttpClient mtlsClient = HttpClient.newBuilder()
                .sslContext(clientBundle.createSslContext())
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        HttpRequest reqWithCert = HttpRequest.newBuilder()
                .uri(URI.create("https://localhost:" + port + "/internal/aircraft/CS-TPA"))
                .header("Authorization", serviceToken)
                .GET()
                .build();

        HttpResponse<String> okRes = mtlsClient.send(reqWithCert, HttpResponse.BodyHandlers.ofString());
        assertThat(okRes.statusCode()).isEqualTo(200);
        assertThat(okRes.body()).contains("CS-TPA");

        // 2. With truststore ONLY (no client certificate) + valid SERVICE JWT -> 403 Forbidden
        SSLContext trustOnlyContext = buildTrustOnlySslContext();
        HttpClient noClientCertClient = HttpClient.newBuilder()
                .sslContext(trustOnlyContext)
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        HttpRequest reqWithoutCert = HttpRequest.newBuilder()
                .uri(URI.create("https://localhost:" + port + "/internal/aircraft/CS-TPA"))
                .header("Authorization", serviceToken)
                .GET()
                .build();

        HttpResponse<String> forbiddenRes = noClientCertClient.send(reqWithoutCert, HttpResponse.BodyHandlers.ofString());
        assertThat(forbiddenRes.statusCode()).isEqualTo(403);
    }

    @Test
    void plainHttpClientFailsHandshakeOnHttpsPort() {
        // A client without SSLContext connecting with standard HTTPS or wrong trust
        HttpClient defaultClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://localhost:" + port + "/actuator/health"))
                .GET()
                .build();

        // Should throw SSLHandshakeException because standard JVM truststore does not have AISafe Dev CA
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> {
            defaultClient.send(request, HttpResponse.BodyHandlers.ofString());
        });
    }

    private SSLContext buildTrustOnlySslContext() throws Exception {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        try (InputStream is = Files.newInputStream(Path.of("certs/truststore.p12"))) {
            trustStore.load(is, sslPassword.toCharArray());
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(null, tmf.getTrustManagers(), null);
        return ctx;
    }
}
