package com.trading.rsi.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Configuration
@EnableWebSecurity
@Profile("!test")
public class SecurityConfig {

    static final String[] PUBLIC_PATHS = {
            "/actuator/health",
            "/actuator/health/**",
            "/football.html",
            "/error",
            "/swagger-ui.html",
            "/swagger-ui/**",
            "/api-docs",
            "/api-docs/**",
            "/v3/api-docs/**",
            "/api/auth/me"
    };

    static final String[] SPA_STATIC_PATHS = {
            "/",
            "/index.html",
            "/dashboard-assets/**",
            "/favicon.ico"
    };

    static Set<GrantedAuthority> extractRolesFromClaims(Map<String, Object> claims) {
        Set<GrantedAuthority> authorities = new HashSet<>();
        if (claims == null || claims.isEmpty()) {
            return authorities;
        }
        addRoles(authorities, claims.get("roles"));
        addRoles(authorities, claims.get("groups"));
        Object realmAccess = claims.get("realm_access");
        if (realmAccess instanceof Map<?, ?> realmMap) {
            addRoles(authorities, realmMap.get("roles"));
        }
        return authorities;
    }

    private static void addRoles(Set<GrantedAuthority> target, Object rawRoles) {
        if (!(rawRoles instanceof Collection<?> roles)) {
            return;
        }
        for (Object item : roles) {
            if (item instanceof String role && !role.isBlank()) {
                String normalized = role.trim().toUpperCase(Locale.ROOT);
                String authority = normalized.startsWith("ROLE_") ? normalized : "ROLE_" + normalized;
                target.add(new SimpleGrantedAuthority(authority));
            }
        }
    }

    static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopesConverter = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Set<GrantedAuthority> authorities = new HashSet<>(scopesConverter.convert(jwt));
            authorities.addAll(extractRolesFromClaims(jwt.getClaims()));
            return authorities;
        });
        return converter;
    }

    static GrantedAuthoritiesMapper oidcAuthoritiesMapper() {
        return authorities -> {
            Set<GrantedAuthority> mapped = new HashSet<>(authorities);
            for (GrantedAuthority authority : authorities) {
                if (authority instanceof OidcUserAuthority oidcAuthority) {
                    mapped.addAll(extractRolesFromClaims(oidcAuthority.getIdToken().getClaims()));
                    if (oidcAuthority.getUserInfo() != null) {
                        mapped.addAll(extractRolesFromClaims(oidcAuthority.getUserInfo().getClaims()));
                    }
                }
            }
            return mapped;
        };
    }

    @Configuration
    @Profile("!test")
    @ConditionalOnProperty(name = "app.security.mode", havingValue = "oidc", matchIfMissing = true)
    static class OidcSecurityConfiguration {

        @Bean
        SecurityFilterChain oidcFilterChain(
                HttpSecurity http,
                ObjectProvider<ClientRegistrationRepository> clientRegistrationRepositoryProvider) throws Exception {
            ClientRegistrationRepository clientRegistrations = clientRegistrationRepositoryProvider.getIfAvailable();

            http
                    .csrf(csrf -> csrf.disable())
                    .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers(PUBLIC_PATHS).permitAll()
                            .requestMatchers(SPA_STATIC_PATHS).permitAll()
                            .requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole("ADMIN", "VIEWER")
                            .requestMatchers("/api/**").hasRole("ADMIN")
                            .anyRequest().authenticated()
                    )
                    .exceptionHandling(ex -> ex
                            .defaultAuthenticationEntryPointFor(
                                    new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                                    PathPatternRequestMatcher.withDefaults().matcher("/api/**")
                            )
                    )
                    .oauth2ResourceServer(oauth2 -> oauth2
                            .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                    );

            if (clientRegistrations != null) {
                DefaultOAuth2AuthorizationRequestResolver authorizationRequestResolver =
                        new DefaultOAuth2AuthorizationRequestResolver(clientRegistrations, "/oauth2/authorization");
                authorizationRequestResolver.setAuthorizationRequestCustomizer(
                        OAuth2AuthorizationRequestCustomizers.withPkce());

                OidcClientInitiatedLogoutSuccessHandler logoutSuccessHandler =
                        new OidcClientInitiatedLogoutSuccessHandler(clientRegistrations);
                logoutSuccessHandler.setPostLogoutRedirectUri("{baseUrl}/");

                http
                        .oauth2Login(oauth2 -> oauth2
                                .authorizationEndpoint(ep -> ep.authorizationRequestResolver(authorizationRequestResolver))
                                .userInfoEndpoint(userInfo -> userInfo.userAuthoritiesMapper(oidcAuthoritiesMapper()))
                                .defaultSuccessUrl("/", true)
                        )
                        .logout(logout -> logout
                                .logoutSuccessHandler(logoutSuccessHandler)
                                .invalidateHttpSession(true)
                                .clearAuthentication(true)
                                .deleteCookies("JSESSIONID")
                        );
            }

            return http.build();
        }
    }

    @Configuration
    @Profile("!test")
    @ConditionalOnProperty(name = "app.security.mode", havingValue = "basic")
    static class BasicSecurityConfiguration {

        @Value("${app.security.user:admin}")
        private String user;

        @Value("${app.security.password:changeme}")
        private String password;

        @Bean
        PasswordEncoder passwordEncoder() {
            return new BCryptPasswordEncoder();
        }

        @Bean
        UserDetailsService userDetailsService(PasswordEncoder passwordEncoder) {
            String encoded = isBcryptHash(password) ? password : passwordEncoder.encode(password);
            return new InMemoryUserDetailsManager(
                    User.withUsername(user)
                            .password(encoded)
                            .roles("ADMIN")
                            .build()
            );
        }

        @Bean
        SecurityFilterChain basicFilterChain(HttpSecurity http) throws Exception {
            http
                    .csrf(csrf -> csrf.disable())
                    .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers(PUBLIC_PATHS).permitAll()
                            .requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole("ADMIN", "VIEWER")
                            .requestMatchers("/api/**").hasRole("ADMIN")
                            .anyRequest().authenticated()
                    )
                    .httpBasic(Customizer.withDefaults());
            return http.build();
        }

        private static boolean isBcryptHash(String value) {
            return value != null && (value.startsWith("$2a$") || value.startsWith("$2b$") || value.startsWith("$2y$"));
        }
    }
}
