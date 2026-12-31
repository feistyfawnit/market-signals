package com.trading.rsi.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.trading.rsi.repository.InstrumentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("oidc-test")
@TestPropertySource(
        locations = "classpath:application-test.properties",
        properties = {
                "app.security.mode=oidc"
        }
)
@Import(OidcSecurityConfigTest.RsaJwtTestConfig.class)
class OidcSecurityConfigTest {

    @TestConfiguration
    static class RsaJwtTestConfig {

        @Bean
        KeyPair testRsaKeyPair() throws Exception {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        }

        @Bean
        JwtDecoder jwtDecoder(KeyPair testRsaKeyPair) {
            return NimbusJwtDecoder.withPublicKey((RSAPublicKey) testRsaKeyPair.getPublic()).build();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private KeyPair testRsaKeyPair;

    @MockitoBean
    private InstrumentRepository instrumentRepository;

    @Test
    void unauthenticatedApiRequest_returns401() throws Exception {
        mockMvc.perform(get("/api/instruments"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void validRs256JwtWithAdminRole_returns200() throws Exception {
        when(instrumentRepository.findAll()).thenReturn(List.of());
        String token = signJwt(
                (RSAPrivateKey) testRsaKeyPair.getPrivate(),
                "user-1",
                Map.of(
                        "preferred_username", "alice",
                        "realm_access", Map.of("roles", List.of("ADMIN"))
                )
        );

        mockMvc.perform(get("/api/instruments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.roles[0]").value("ADMIN"));
    }

    @Test
    void validRs256JwtWithViewerRole_allowsGet_forbidsWrite() throws Exception {
        when(instrumentRepository.findAll()).thenReturn(List.of());
        String token = signJwt(
                (RSAPrivateKey) testRsaKeyPair.getPrivate(),
                "viewer-1",
                Map.of("roles", List.of("VIEWER"))
        );

        mockMvc.perform(get("/api/instruments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/trading/kill-switch/activate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void validRs256JwtWithMissingOrWrongRole_returns403() throws Exception {
        String noRolesToken = signJwt((RSAPrivateKey) testRsaKeyPair.getPrivate(), "user-2", Map.of());
        mockMvc.perform(get("/api/instruments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + noRolesToken))
                .andExpect(status().isForbidden());

        String wrongRoleToken = signJwt(
                (RSAPrivateKey) testRsaKeyPair.getPrivate(),
                "user-3",
                Map.of("roles", List.of("GUEST"))
        );
        mockMvc.perform(get("/api/instruments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongRoleToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidSignatureJwt_returns401() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair untrustedKeyPair = generator.generateKeyPair();

        String forgedToken = signJwt(
                (RSAPrivateKey) untrustedKeyPair.getPrivate(),
                "attacker",
                Map.of("roles", List.of("ADMIN"))
        );

        mockMvc.perform(get("/api/instruments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + forgedToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publicEndpoints_accessibleWithoutAuth() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/football.html"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false))
                .andExpect(jsonPath("$.mode").value("oidc"));
    }

    private static String signJwt(RSAPrivateKey privateKey, String subject, Map<String, Object> extraClaims)
            throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .subject(subject)
                .issuer("https://issuer.example.test/realms/market-signals")
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)));
        extraClaims.forEach(builder::claim);

        SignedJWT signedJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), builder.build());
        signedJwt.sign(new RSASSASigner(privateKey));
        return signedJwt.serialize();
    }
}
