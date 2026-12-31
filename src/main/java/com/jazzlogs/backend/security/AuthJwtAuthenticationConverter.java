package com.jazzlogs.backend.security;

import java.util.List;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import com.jazzlogs.backend.user.UserRepository;

import lombok.AllArgsConstructor;

/**
 * Maps a validated auth provider (Clerk) JWT to Spring Security authorities
 * based on the role stored in our own Postgres User row — the provider only
 * says who the user is, never what they may do.
 * A JWT for an auth_user_id that hasn't hit the app yet gets no authorities
 * — the User row gets created on first request (see UserService), and until
 * then it simply can't pass any role-gated endpoint.
 */
@Component
@AllArgsConstructor
public class AuthJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserRepository userRepository;

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        List<GrantedAuthority> authorities = userRepository.findByAuthUserId(jwt.getSubject())
            .<List<GrantedAuthority>>map(user -> List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name())))
            .orElseGet(List::of);

        return new JwtAuthenticationToken(jwt, authorities);
    }
}
