# Collection bindings (APP)

Each S++ collection declaration, for example `BookQueue[] bids ordered by price unique;`, has a default implementation
(`com.servpp.calc.RingList`, an ordered FIFO ring). APP may bind a collection to another implementation class. The
business `.spp` is unchanged; results must be identical for valid input.

```app
bind MarketAccount.bids implementation "spp.lib.SteppedOrderedMap" { step: "0.01"; low: "50.00"; slots: "10000"; };
bind BookQueue.items    implementation "spp.lib.MonotonicFifoRing" { capacity: "64"; };
bind MarketAccount.fresh : ring;        // the default ring, spelled as before
```

- `implementation` is spelled like the PHY technical-service key. The class needs a public no-argument constructor and
  implements `spp.lib.SppCollection<E>`; the `{ key: "value"; }` block is passed, uninterpreted, to `configure(Map)`.
- For every bound collection the compiler generates `<package>.<domain>.collection.<Owner><Field>Collection`, an interface
  that extends `SppCollection<Element>` (ordered iteration, `findByKey`, `insertOrdered`, `removeIdentity`, `best`/`worst`,
  `checkpoint`, `copy`) and carries the binding. A hand-written class may implement it.
- Unbound collections generate nothing new: output is byte-identical to before.

## System library (`spp.lib`, module calc-engine)

| Class | Use | Parameters |
| --- | --- | --- |
| `MonotonicFifoRing` | order key only grows; every insert is an append; a lower key fails with `SPP_COLLECTION_NOT_MONOTONIC` | `capacity` (hint) |
| `SteppedOrderedMap` | unique decimal key; keys on the grid `low + n*step` are addressed directly, any other key goes to a sorted fallback; correct for any keys | `step`, `low`, `slots` (hints) |
| `LongColumnStore` | fixed-capacity columns of `long` fields; fails closed with `COLUMN_STORE_FULL` | constructor |

Each has property tests against the default ring (`appframe` `SppLibCollectionsTest`). The hosted push lane does not
yet consume bindings: for it a bound collection behaves as the default ring, and the `hosted.book.*`/`hosted.rows.*` keys
still apply.
