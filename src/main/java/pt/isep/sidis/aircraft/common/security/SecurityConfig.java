package pt.isep.sidis.aircraft.common.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.util.Optional;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final AuthTokenFilter authTokenFilter;
    private final MtlsEnforcementFilter mtlsEnforcementFilter;
    private final AuditLogFilter auditLogFilter;
    private final KeycloakJwtAuthenticationConverter keycloakConverter;
    private final Optional<JwtDecoder> jwtDecoder;
    private final boolean oauth2Enabled;

    public SecurityConfig(AuthTokenFilter authTokenFilter,
                          MtlsEnforcementFilter mtlsEnforcementFilter,
                          AuditLogFilter auditLogFilter,
                          KeycloakJwtAuthenticationConverter keycloakConverter,
                          Optional<JwtDecoder> jwtDecoder,
                          @Value("${sidis.oauth2.enabled:false}") boolean oauth2Enabled) {
        this.authTokenFilter = authTokenFilter;
        this.mtlsEnforcementFilter = mtlsEnforcementFilter;
        this.auditLogFilter = auditLogFilter;
        this.keycloakConverter = keycloakConverter;
        this.jwtDecoder = jwtDecoder;
        this.oauth2Enabled = oauth2Enabled;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint(
                        (req, res, ex) -> res.sendError(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized")))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/error").permitAll()
                        // service-to-service only: never callable with a normal user token
                        .requestMatchers("/internal/**").hasRole(JwtUtils.SERVICE_ROLE)
                        // Write operations enforced at HTTP filter layer (AUDITOR and FLIGHT_PLANNER are never permitted to mutate fleet/maintenance)
                        .requestMatchers(HttpMethod.POST, "/api/aircrafts/**").hasAnyRole("ADMIN", "AIRCRAFT_MECHANIC")
                        .requestMatchers(HttpMethod.PATCH, "/api/aircrafts/**").hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER", "MAINTENANCE_TECHNICIAN")
                        .requestMatchers(HttpMethod.POST, "/api/maintenance-templates/**").hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER", "MAINTENANCE_TECHNICIAN")
                        .requestMatchers(HttpMethod.PATCH, "/api/maintenance-templates/**").hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER", "MAINTENANCE_TECHNICIAN")
                        .requestMatchers(HttpMethod.POST, "/api/maintenance-records/**").hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER", "MAINTENANCE_TECHNICIAN")
                        .requestMatchers(HttpMethod.PATCH, "/api/maintenance-records/**").hasAnyRole("ADMIN", "MAINTENANCE_ENGINEER", "MAINTENANCE_TECHNICIAN")
                        .requestMatchers(HttpMethod.POST, "/api/v3/aircraft/projections/rebuild").hasAnyRole("ADMIN", "MAINTENANCE_SUPERVISOR")
                        .requestMatchers("/api/**").hasAnyRole(
                                "ADMIN", "AUDITOR", "FLIGHT_PLANNER", "MAINTENANCE_ENGINEER",
                                "MAINTENANCE_TECHNICIAN", "MAINTENANCE_SUPERVISOR", "ATCC", "AIRCRAFT_MECHANIC")
                        .anyRequest().authenticated());

        http.addFilterBefore(mtlsEnforcementFilter, UsernamePasswordAuthenticationFilter.class);

        if (oauth2Enabled && jwtDecoder.isPresent()) {
            http.oauth2ResourceServer(oauth2 -> oauth2
                    .jwt(jwt -> jwt.decoder(jwtDecoder.get()).jwtAuthenticationConverter(keycloakConverter)));
            http.addFilterAfter(auditLogFilter, org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class);
        } else {
            http.addFilterBefore(authTokenFilter, UsernamePasswordAuthenticationFilter.class);
            http.addFilterAfter(auditLogFilter, AuthTokenFilter.class);
        }

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
