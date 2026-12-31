package com.jazzlogs.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

// A token Clerk minted for another site on the same instance must be turned
// away even though its signature, expiry and issuer are all fine.
class AuthorizedPartyValidatorTest {

    private final AuthorizedPartyValidator validator =
        new AuthorizedPartyValidator(List.of("http://localhost:3000", " https://jazzlogs.app "));

    @Test
    void ourFrontend_isAccepted() {
        assertThat(validator.validate(token("https://jazzlogs.app")).hasErrors()).isFalse();
    }

    @Test
    void anotherSite_isRejected() {
        assertThat(validator.validate(token("https://evil.example")).hasErrors()).isTrue();
    }

    @Test
    void aTokenWithNoAuthorizedParty_isRejected() {
        assertThat(validator.validate(token(null)).hasErrors()).isTrue();
    }

    private static Jwt token(String azp) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .subject("user_2abc")
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(60));
        if (azp != null) {
            builder.claim("azp", azp);
        }
        return builder.build();
    }
}
