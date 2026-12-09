package com.payflow.merchant.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless JWT resource server. Tokens are validated again here (signature, issuer,
 * audience, expiry) even though the gateway already checked them: the service must not
 * trust that every caller came through the gateway.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus",
                                "/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/merchants/me").hasRole("MERCHANT")
                        .requestMatchers(HttpMethod.POST, "/api/v1/merchants").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/merchants").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/merchants/*/status").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/merchants/current").hasRole("MERCHANT")
                        .requestMatchers("/api/v1/diagnostics/admin").hasRole("ADMIN")
                        .requestMatchers("/api/v1/diagnostics/**").hasAnyRole("ADMIN", "MERCHANT")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()));
        return http.build();
    }
}
