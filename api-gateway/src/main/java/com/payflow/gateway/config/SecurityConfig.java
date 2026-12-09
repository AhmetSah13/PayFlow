package com.payflow.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

/**
 * The gateway rejects unauthenticated traffic before it reaches any service.
 * Fine-grained, resource-level authorization stays in the owning service.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(exchange -> exchange
                        // Actuator itself listens on the internal management port (not published on the host).
                        .pathMatchers("/livez", "/readyz", "/actuator/health/**", "/actuator/info",
                                "/actuator/prometheus", "/api-docs/*").permitAll()
                        // Swagger UI (static page + its config). "Try it out" calls still need a bearer token.
                        .pathMatchers("/swagger-ui.html", "/swagger-ui/**", "/webjars/swagger-ui/**",
                                "/v3/api-docs/swagger-config").permitAll()
                        .pathMatchers("/api/**").hasAnyRole("ADMIN", "MERCHANT")
                        .anyExchange().denyAll())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()))
                .build();
    }
}
