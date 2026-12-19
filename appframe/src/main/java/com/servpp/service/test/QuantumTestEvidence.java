package com.servpp.service.test;

import com.servpp.service.transaction.QuantumAttributeValue;
import com.servpp.service.transaction.QuantumJournalEntry;
import java.util.List;

/** Application-side observation of test commands and their actual balances in an external store. */
public interface QuantumTestEvidence {
    void observeTest();
    List<QuantumJournalEntry> findAll();
    List<QuantumAttributeValue> findCurrentValues();
}
