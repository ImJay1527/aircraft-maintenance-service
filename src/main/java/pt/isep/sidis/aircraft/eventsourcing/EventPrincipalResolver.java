package pt.isep.sidis.aircraft.eventsourcing;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Resolves the identity of the authenticated principal from the security context (JWT)
 * so every stored domain event acts as a non-repudiable audit record.
 */
@Component
public class EventPrincipalResolver {

    public String currentPrincipal() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return "system";
        }
        String name = auth.getName();
        if (name == null || name.isBlank() || "anonymousUser".equalsIgnoreCase(name)) {
            return "system";
        }
        return name;
    }
}
