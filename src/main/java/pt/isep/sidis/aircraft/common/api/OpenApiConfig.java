package pt.isep.sidis.aircraft.common.api;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3 specification metadata and JWT bearer security definition (WP5).
 */
@Configuration
@OpenAPIDefinition(
        info = @Info(
                title = "AISafe Aircraft & Maintenance Service API",
                version = "3.0.0",
                description = "Distributed aircraft fleet, event-sourced state/audit queries (v3), "
                        + "maintenance management, and internal service endpoints for AISafe (Group 8)."
        ),
        security = @SecurityRequirement(name = "bearerAuth")
)
@SecurityScheme(
        name = "bearerAuth",
        type = SecuritySchemeType.HTTP,
        scheme = "bearer",
        bearerFormat = "JWT"
)
public class OpenApiConfig {
}
