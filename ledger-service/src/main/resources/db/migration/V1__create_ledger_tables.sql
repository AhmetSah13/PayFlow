-- Minimal double-entry ledger. Journals and entries are append-only.

CREATE TABLE journals (
    id                  uuid         PRIMARY KEY,
    -- Business operation identifier (e.g. PAYMENT:<paymentId>, REFUND:<refundId>); prevents duplicate postings.
    business_reference  varchar(100) NOT NULL,
    journal_type        varchar(32)  NOT NULL,
    merchant_id         uuid         NOT NULL,
    payment_id          uuid         NOT NULL,
    refund_id           uuid,
    reversed_journal_id uuid         REFERENCES journals (id),
    currency            varchar(3)   NOT NULL,
    created_at          timestamptz  NOT NULL,
    CONSTRAINT uk_journals_business_reference UNIQUE (business_reference),
    -- A journal can be reversed at most once.
    CONSTRAINT uk_journals_reversed_journal UNIQUE (reversed_journal_id),
    CONSTRAINT ck_journals_type CHECK (journal_type IN ('PAYMENT', 'REFUND_REVERSAL')),
    CONSTRAINT ck_journals_currency CHECK (currency = 'TRY'),
    CONSTRAINT ck_journals_reversal_fields CHECK (
        (journal_type = 'PAYMENT' AND refund_id IS NULL AND reversed_journal_id IS NULL)
        OR (journal_type = 'REFUND_REVERSAL' AND refund_id IS NOT NULL AND reversed_journal_id IS NOT NULL))
);

-- At most one payment journal per payment.
CREATE UNIQUE INDEX uk_journals_payment ON journals (payment_id) WHERE journal_type = 'PAYMENT';
CREATE INDEX idx_journals_merchant_created ON journals (merchant_id, created_at DESC);

CREATE TABLE journal_entries (
    id         bigint        GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    journal_id uuid          NOT NULL REFERENCES journals (id),
    account    varchar(32)   NOT NULL,
    direction  varchar(6)    NOT NULL,
    amount     numeric(19,2) NOT NULL,
    currency   varchar(3)    NOT NULL,
    CONSTRAINT ck_journal_entries_account CHECK (account IN ('CLEARING', 'MERCHANT_PAYABLE', 'PLATFORM_FEE_REVENUE')),
    CONSTRAINT ck_journal_entries_direction CHECK (direction IN ('DEBIT', 'CREDIT')),
    CONSTRAINT ck_journal_entries_amount CHECK (amount > 0),
    CONSTRAINT ck_journal_entries_currency CHECK (currency = 'TRY')
);

CREATE INDEX idx_journal_entries_journal ON journal_entries (journal_id);

-- Financial records are never updated or deleted; corrections are new (reversal) journals.
CREATE FUNCTION reject_ledger_mutation() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'Ledger records are immutable: % on % is not allowed', TG_OP, TG_TABLE_NAME;
END;
$$;

CREATE TRIGGER journals_immutable
    BEFORE UPDATE OR DELETE ON journals
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();
CREATE TRIGGER journals_no_truncate
    BEFORE TRUNCATE ON journals
    FOR EACH STATEMENT EXECUTE FUNCTION reject_ledger_mutation();
CREATE TRIGGER journal_entries_immutable
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();
CREATE TRIGGER journal_entries_no_truncate
    BEFORE TRUNCATE ON journal_entries
    FOR EACH STATEMENT EXECUTE FUNCTION reject_ledger_mutation();
