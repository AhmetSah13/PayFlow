package com.payflow.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;

import io.micrometer.observation.ObservationPredicate;

/**
 * Container health checks and Prometheus scrapes (management port), plus /livez and /readyz, are polled every few
 * seconds. Without this filter each of them would be a root trace in Jaeger, burying the business traces.
 */
@Configuration
class ObservabilityConfig {

    @Bean
    ObservationPredicate skipProbeRequests() {
        return (name, context) -> {
            if (!(context instanceof ServerRequestObservationContext request)) {
                return true;
            }
            String path = request.getCarrier().getPath().value();
            return !(path.startsWith("/actuator") || path.equals("/livez") || path.equals("/readyz"));
        };
    }
}
