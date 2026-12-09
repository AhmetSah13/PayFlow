package com.payflow.payment.provider;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SimulatedAuthorizationRepository extends JpaRepository<SimulatedAuthorization, UUID> {

    Optional<SimulatedAuthorization> findByPaymentId(UUID paymentId);
}
