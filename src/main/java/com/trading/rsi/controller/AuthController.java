package com.trading.rsi.controller;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final String securityMode;
    private final boolean oidcLoginEnabled;

    public AuthController(
            @Value("${app.security.mode:oidc}") String securityMode,
            ObjectProvider<ClientRegistrationRepository> clientRegistrationRepositoryProvider) {
        this.securityMode = securityMode;
        this.oidcLoginEnabled = "oidc".equalsIgnoreCase(securityMode)
                && clientRegistrationRepositoryProvider.getIfAvailable() != null;
    }

    @GetMapping("/me")
    public AuthStatus me(Authentication authentication) {
        boolean authenticated = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);

        String loginUrl = oidcLoginEnabled ? "/oauth2/authorization/oidc" : null;
        String logoutUrl = oidcLoginEnabled ? "/logout" : null;

        if (!authenticated) {
            return new AuthStatus(false, securityMode, null, List.of(), loginUrl, logoutUrl);
        }

        List<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> a.substring("ROLE_".length()))
                .sorted()
                .toList();

        return new AuthStatus(true, securityMode, resolveUsername(authentication), roles, loginUrl, logoutUrl);
    }

    private static String resolveUsername(Authentication authentication) {
        Object principal = authentication.getPrincipal();
        if (principal instanceof OidcUser oidcUser) {
            return firstNonBlank(
                    oidcUser.getPreferredUsername(),
                    oidcUser.getEmail(),
                    oidcUser.getFullName(),
                    oidcUser.getName()
            );
        }
        if (principal instanceof Jwt jwt) {
            return firstNonBlank(
                    jwt.getClaimAsString("preferred_username"),
                    jwt.getClaimAsString("email"),
                    jwt.getSubject()
            );
        }
        return authentication.getName();
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return "unknown";
    }

    public record AuthStatus(
            boolean authenticated,
            String mode,
            String username,
            List<String> roles,
            String loginUrl,
            String logoutUrl
    ) {}
}
