package com.payflow.merchant.merchant;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "merchants")
public class Merchant {

    @Id
    private UUID id;

    @Column(nullable = false, length = 100)
    private String name;

    /** Keycloak user id ({@code sub} claim). The only trusted link between a token and a merchant. */
    @Column(name = "keycloak_subject", nullable = false, length = 64, updatable = false)
    private String keycloakSubject;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private MerchantStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Null until persisted; lets Spring Data treat new entities with assigned UUIDs as new. */
    @Version
    private Long version;

    protected Merchant() {
    }

    public static Merchant create(String name, String keycloakSubject, Instant now) {
        Merchant merchant = new Merchant();
        merchant.id = UUID.randomUUID();
        merchant.name = Objects.requireNonNull(name).strip();
        merchant.keycloakSubject = Objects.requireNonNull(keycloakSubject);
        merchant.status = MerchantStatus.ACTIVE;
        merchant.createdAt = now;
        merchant.updatedAt = now;
        return merchant;
    }

    public void changeStatus(MerchantStatus newStatus, Instant now) {
        if (status != Objects.requireNonNull(newStatus)) {
            status = newStatus;
            updatedAt = now;
        }
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getKeycloakSubject() {
        return keycloakSubject;
    }

    public MerchantStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
