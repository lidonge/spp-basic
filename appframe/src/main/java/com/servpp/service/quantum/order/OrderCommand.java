package com.servpp.service.quantum.order;

import java.math.BigDecimal;

/**
 * A command a {@code quantum order} service sends to the order port: the lowering of one order statement
 * (design OPEX2SPP V0.8, section 14.8). The record names follow the engine commands {@code Limit}, {@code Market}
 * and {@code Cancel}. The engine, not the service, expands a command into same-asset transfers.
 *
 * <p>{@code key} is the idempotency key: the id of the enclosing source transaction plus the order unit. A retry of
 * the same request returns the original result; the same key with different content is refused.
 */
public sealed interface OrderCommand {
    /** The unit (the APP {@code order resource(unit)}) the command is addressed to. */
    String unit();
    String key();
    /** The matching space: the market key and the asset pair and ticks read from the market participant. */
    Space space();

    record Space(String key, String paymentAsset, String commodityAsset, BigDecimal priceTick, BigDecimal quantityTick) { }

    /** An account position as the engine keys it; the asset code is a fact of the position. */
    record Position(String key, String owner, String asset) { }

    /** The limit of the debited position from the scenario call site; a null end is unlimited. */
    record Bounds(BigDecimal minimum, BigDecimal maximum) { }

    /** {@code limit}: all fields are required; {@code tif} is the enum member name. */
    record Limit(String unit, String key, Space space, Position pay, Position receive, Bounds payBound,
                 BigDecimal qty, BigDecimal price, String tif, BigDecimal makerRate, BigDecimal takerRate) implements OrderCommand { }

    /** {@code market}: exactly one of {@code budget} and {@code qty} has a value; the engine judges it. */
    record Market(String unit, String key, Space space, Position pay, Position receive, Bounds payBound,
                  BigDecimal budget, BigDecimal qty, BigDecimal takerRate) implements OrderCommand { }

    /** {@code cancel}: no endpoints and no bounds; the owner is the principal. */
    record Cancel(String unit, String key, Space space, String orderId, String principal) implements OrderCommand { }
}
