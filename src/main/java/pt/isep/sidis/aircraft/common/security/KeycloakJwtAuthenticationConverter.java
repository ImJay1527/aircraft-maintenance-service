package pt.isep.sidis.aircraft.common.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Extracts Spring Security ROLE_* authorities from Keycloak JWT claims
 * (realm_access.roles, resource_access.*.roles, roles, or role).
 */
@Component
public class KeycloakJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>();

        Object realmAccessObj = jwt.getClaim("realm_access");
        if (realmAccessObj instanceof Map<?, ?> realmAccess) {
            extractRolesFromCollection(realmAccess.get("roles"), authorities);
        }

        Object resourceAccessObj = jwt.getClaim("resource_access");
        if (resourceAccessObj instanceof Map<?, ?> resourceAccess) {
            for (Object clientEntry : resourceAccess.values()) {
                if (clientEntry instanceof Map<?, ?> clientMap) {
                    extractRolesFromCollection(clientMap.get("roles"), authorities);
                }
            }
        }

        extractRolesFromCollection(jwt.getClaim("roles"), authorities);

        String legacyRole = jwt.getClaimAsString("role");
        if (legacyRole != null && !legacyRole.isBlank()) {
            for (String part : legacyRole.split(",")) {
                addNormalizedRole(part, authorities);
            }
        }

        String principal = jwt.getClaimAsString("preferred_username");
        if (principal == null || principal.isBlank()) {
            principal = jwt.getSubject();
        }
        return new JwtAuthenticationToken(jwt, authorities, principal);
    }

    private static void extractRolesFromCollection(Object rolesObj, Set<GrantedAuthority> target) {
        if (rolesObj instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) {
                    addNormalizedRole(item.toString(), target);
                }
            }
        }
    }

    private static void addNormalizedRole(String rawRole, Set<GrantedAuthority> target) {
        if (rawRole == null || rawRole.isBlank()) {
            return;
        }
        String normalized = rawRole.trim().toUpperCase();
        if (normalized.startsWith("ROLE_")) {
            normalized = normalized.substring(5);
        }
        if (!normalized.isBlank()) {
            target.add(new SimpleGrantedAuthority("ROLE_" + normalized));
        }
    }
}
