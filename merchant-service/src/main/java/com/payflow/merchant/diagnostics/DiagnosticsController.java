package com.payflow.merchant.diagnostics;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Phase 1 diagnostic endpoints. They demonstrate gateway routing, JWT validation and
 * role-based authorization end to end. They expose no business data.
 */
@RestController
@RequestMapping("/api/v1/diagnostics")
class DiagnosticsController {

    private final String serviceName;

    DiagnosticsController(@Value("${spring.application.name}") String serviceName) {
        this.serviceName = serviceName;
    }

    /** Any authenticated PayFlow user (ADMIN or MERCHANT). */
    @GetMapping("/whoami")
    WhoAmIResponse whoAmI(JwtAuthenticationToken authentication) {
        return new WhoAmIResponse(
                serviceName,
                authentication.getName(),
                authentication.getToken().getClaimAsString("preferred_username"),
                authentication.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .sorted()
                        .toList());
    }

    /** ADMIN only; used to verify that a MERCHANT token receives HTTP 403. */
    @GetMapping("/admin")
    AdminCheckResponse adminCheck() {
        return new AdminCheckResponse(serviceName, "ADMIN access granted");
    }

    record WhoAmIResponse(String service, String subject, String username, List<String> authorities) {
    }

    record AdminCheckResponse(String service, String message) {
    }
}
