package com.payflow.merchant.merchant;

import java.time.Clock;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MerchantService {

    private final MerchantRepository merchants;
    private final Clock clock;

    MerchantService(MerchantRepository merchants, Clock clock) {
        this.merchants = merchants;
        this.clock = clock;
    }

    /**
     * Creates an ACTIVE merchant mapped to a Keycloak subject. The mapping is asserted by an
     * administrator; the unique constraint guarantees one merchant per identity even under concurrency.
     */
    public Merchant create(String name, String keycloakSubject) {
        if (merchants.existsByKeycloakSubject(keycloakSubject)) {
            throw MerchantErrors.subjectAlreadyMapped();
        }
        try {
            return merchants.saveAndFlush(Merchant.create(name, keycloakSubject, clock.instant()));
        } catch (DataIntegrityViolationException concurrentInsert) {
            throw MerchantErrors.subjectAlreadyMapped();
        }
    }

    @Transactional
    public Merchant changeStatus(UUID merchantId, MerchantStatus status) {
        Merchant merchant = merchants.findById(merchantId).orElseThrow(MerchantErrors::notFound);
        merchant.changeStatus(status, clock.instant());
        return merchant;
    }

    @Transactional(readOnly = true)
    public Merchant findBySubject(String keycloakSubject) {
        return merchants.findByKeycloakSubject(keycloakSubject).orElseThrow(MerchantErrors::notRegistered);
    }

    @Transactional(readOnly = true)
    public Page<Merchant> list(Pageable pageable) {
        return merchants.findAll(pageable);
    }
}
