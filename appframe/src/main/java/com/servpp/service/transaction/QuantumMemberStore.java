package com.servpp.service.transaction;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** A store that settles ordered membership edits together with a boundary's keyed positions. */
public interface QuantumMemberStore {
    record Member(String key, String detail, Map<String, BigDecimal> balances, Object version) {}

    String number(String prefix);
    List<Member> members(String collection, String owner, String key);
    void change(TransactionContext context, String collection, String owner, String type, String key,
                Object order, boolean unique, List<String> attributes, Object value, Object version, boolean add);
    void populate(Object target, String detail);
}
