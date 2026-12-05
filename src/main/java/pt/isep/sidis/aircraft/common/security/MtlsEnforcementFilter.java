package pt.isep.sidis.aircraft.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.cert.X509Certificate;

/**
 * Enforces mutual TLS (mTLS) client certificate presentation on internal service-to-service
 * endpoints (/internal/**) when TLS is active.
 */
@Component
public class MtlsEnforcementFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(MtlsEnforcementFilter.class);
    private static final String X509_ATTRIBUTE = "jakarta.servlet.request.X509Certificate";

    private final boolean enforceInternalMtls;

    public MtlsEnforcementFilter(@Value("${sidis.mtls.enforce-internal:false}") boolean enforceInternalMtls) {
        this.enforceInternalMtls = enforceInternalMtls;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (enforceInternalMtls && request.isSecure() && isInternalEndpoint(request)) {
            X509Certificate[] certs = (X509Certificate[]) request.getAttribute(X509_ATTRIBUTE);
            if (certs == null || certs.length == 0) {
                log.warn("Rejected internal request {} without verified mTLS client certificate", request.getRequestURI());
                response.sendError(HttpServletResponse.SC_FORBIDDEN,
                        "mTLS client certificate required for internal endpoints");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private static boolean isInternalEndpoint(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith("/internal/");
    }
}
