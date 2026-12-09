package com.payflow.merchant.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

import io.micrometer.observation.ObservationPredicate;

/**
 * Container health checks and Prometheus scrapes hit /actuator every few seconds. Without this filter each of them
 * would be a root trace in Jaeger (and an http.server.requests series), burying the business traces.
 */
@Configuration
class ObservabilityConfig {

    @Bean
    ObservationPredicate skipActuatorRequests() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext request
                && request.getCarrier().getRequestURI().startsWith("/actuator"));
    }
}
