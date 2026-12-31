package com.jazzlogs.backend.security;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Accepts a token only if it was issued for one of our own frontends: Clerk
 * puts the origin that asked for it in {@code azp}, and a token minted for
 * another site using the same Clerk instance must not work here. Spring
 * Boot's auto-configured JwtDecoder picks this bean up and runs it after the
 * signature, expiry and issuer checks.
 */
@Component
public class AuthorizedPartyValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error UNKNOWN_PARTY =
        new OAuth2Error("invalid_token", "The token was not issued for this application", null);

    private final List<String> authorizedParties;

    public AuthorizedPartyValidator(@Value("${app.auth.authorized-parties}") List<String> authorizedParties) {
        this.authorizedParties = authorizedParties.stream().map(String::strip).filter(party -> !party.isEmpty()).toList();
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        String party = token.getClaimAsString("azp");
        return party != null && authorizedParties.contains(party)
            ? OAuth2TokenValidatorResult.success()
            : OAuth2TokenValidatorResult.failure(UNKNOWN_PARTY);
    }
}
