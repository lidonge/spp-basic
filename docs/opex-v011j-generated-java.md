# OPEX v011j generated Java

The golden file covers `recordBuy`, `recordSell`, `cancelOrder`, and `reconcile` from the OPEX `OrderBook` push group. The publisher writes the source from the checked SPP and APP fixture, and `OpexV011RuntimeTest.orderBookHostedJavaMatchesGolden` checks the full text. To regenerate it after an intentional change, run this from the Basic checkout and review the resulting diff.

```sh
mvn -Pbasic -pl :generator -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=OpexV011RuntimeTest#orderBookHostedJavaMatchesGolden \
  -Dspp.golden.update=true test
```

| S++ or APP construct in `reconcile` | Generated Java |
| --- | --- |
| Participants as service arguments, scalar and array fields | Typed arguments and row fields. Compact declared decimals have `long` storage. [Golden line 954](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L954) |
| Empty report arrays, local passes, role construction and `+=` | Report fields call `clear`. `passes` uses a calculation-local collection. Each `new MatchPass()` constructs a typed row. [Golden line 955](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L955) |
| `for`, `if`, `break`, `continue` and per-pass reset | Java loops and branches follow the source, including its bid and ask resets. [Golden line 984](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L984) |
| `-market.bids[price >= al.price]` | Calls the typed array's declared-key range operator and iterates the selected levels in reverse. [Golden line 1020](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L1020), [range call](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L1494) |
| `bidFirst`, `min`, budget division, `roundDown` and plan writes | Direct comparison, arithmetic and assignment preserve source order. Budget amounts still use `BigDecimal`. [Golden line 1035](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L1035) |
| FOK preflight, killed remainder and retry | Typed remainder, quantity and claim transfers, and loop control. [Golden line 1081](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L1081) |
| Fee rounding, `a.f -> b.g : q`, and `report.fills += fill` | Fee expressions evaluate before settlement. Each compact transfer computes both checked results, records one paired undo entry, then assigns both fields. The report append passes a typed `Fill`. [Golden line 1151](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L1151) |
| IOC cancellation, clear `market.fresh`, retirement and APP rollback check | Returns the remaining quantity, clears the collection, visits retire conditions, and requests rollback if `checkReconciled` rejects. [Golden line 1229](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L1229), [rollback call](../generator/src/test/resources/golden/spp/gen/opexv11/Push_OrderBook.java#L1290) |

This fixture implements the v011j maintainer request of 2026-12-06 from Basic `b45b08c` and follows [CORE-1 of the public extension requirements](../EXTENSION-CONTRACTS.md#core-1-business-behavior-and-persistence), revision 1 at `909a673`.
