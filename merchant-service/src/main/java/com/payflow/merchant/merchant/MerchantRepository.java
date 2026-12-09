package com.payflow.merchant.merchant;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface MerchantRepository extends JpaRepository<Merchant, UUID> {

    Optional<Merchant> findByKeycloakSubject(String keycloakSubject);

    boolean existsByKeycloakSubject(String keycloakSubject);
}
