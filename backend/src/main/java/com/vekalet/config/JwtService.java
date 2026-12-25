package com.vekalet.config;

import com.vekalet.user.UserEntity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class JwtService {

    public static final String ISSUER = "vekalet-sistemi";

    private final JwtEncoder jwtEncoder;
    private final Clock clock;
    private final long expirationMinutes;

    public JwtService(
            JwtEncoder jwtEncoder,
            Clock clock,
            @Value("${app.jwt.expiration-minutes:60}") long expirationMinutes
    ) {
        this.jwtEncoder = jwtEncoder;
        this.clock = clock;
        this.expirationMinutes = expirationMinutes;
    }

    public String generateToken(UserEntity user) {
        Instant now = Instant.now(clock);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .id(UUID.randomUUID().toString())
                .issuer(ISSUER)
                .issuedAt(now)
                .expiresAt(now.plus(expirationMinutes, ChronoUnit.MINUTES))
                .subject(user.getUsername())
                .claim("uid", user.getId())
                .claim("fullName", user.getFullName())
                .claim("role", user.getRole().getName().name())
                .claim("roles", List.of(user.getRole().getName().name()))
                .build();

        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
