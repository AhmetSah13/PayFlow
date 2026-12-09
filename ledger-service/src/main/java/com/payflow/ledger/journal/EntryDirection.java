package com.payflow.ledger.journal;

public enum EntryDirection {
    DEBIT,
    CREDIT;

    EntryDirection opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }
}
