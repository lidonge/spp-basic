package com.servpp.service.quantum.order;

import java.math.BigDecimal;
import java.util.List;

/** The command result the generated service copies into the result participant's fixed slots. */
public record OrderResult(String orderId, Status status, BigDecimal remaining, List<Fill> fills) {
    public enum Status { NEW, PARTIALLY_FILLED, FILLED, CANCELED, REJECTED }

    /** One fill of this submission: maker price, commodity quantity, exact payment amount, the placer's fee in the received asset. */
    public record Fill(BigDecimal price, BigDecimal quantity, BigDecimal amount, BigDecimal fee, String feeAsset) { }

    public OrderResult {
        fills = fills == null ? List.of() : List.copyOf(fills);
    }
}
