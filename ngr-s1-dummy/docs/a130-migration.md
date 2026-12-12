# A-130 transfer migration

A-130 confines every `->` statement to a `quantum update`. The compiler
reports `QUANTUM_TRANSFER_IN_CALCULATE` at each transfer in an `atomic calculate`,
including transfers inside control flow. Move the transfers to the update, keep
the service call in the scenario transaction, and put debit bounds at the call.

The Basic migration starts at `1691d9bdf39b58fd3b72c7024339f46c567e8edf`.
It preserves the OPEX v0.9 locked matching and refund artifact contract
(Extension Contracts revision 1, CORE-1) by allowing checked pushdown of a
declared quantum update. The custom-services examples still cover repeated
identities and funding a new row in the same JDBC transaction as its insert.
The distribution scenario declares the existing `HoldPayout` contract. Its
call uses the same minimum of 2 when no contract minimum is supplied.

## Follow-up outside Basic

The scan inspected `~/sppj/leadkit/xbod2spp`, `~/sppj/carddemo2spp`,
`~/sppj/genapp2spp`, and `~/sppj/opex2spp` read-only. Paths below are relative
to `~/sppj`. The line identifies the transfer and the final column identifies
the enclosing calculate. The scan found 24 transfers, all in the OPEX2SPP design and sketch below.

| File and line | Calculate |
| --- | --- |
| `opex2spp/design-v0.9.md:184` | `matchOrder` |
| `opex2spp/design-v0.9.md:185` | `matchOrder` |
| `opex2spp/design-v0.9.md:186` | `matchOrder` |
| `opex2spp/design-v0.9.md:187` | `matchOrder` |
| `opex2spp/design-v0.9.md:192` | `matchOrder` |
| `opex2spp/design-v0.9.md:193` | `matchOrder` |
| `opex2spp/design-v0.9.md:194` | `matchOrder` |
| `opex2spp/design-v0.9.md:195` | `matchOrder` |
| `opex2spp/design-v0.9.md:197` | `matchOrder` |
| `opex2spp/design-v0.9.md:223` | `matchOrder` |
| `opex2spp/design-v0.9.md:225` | `matchOrder` |
| `opex2spp/design-v0.9.md:278` | `refundResting` |
| `opex2spp/design-v0.9.md:279` | `refundResting` |
| `opex2spp/pool-abstraction-sketch-v0.spp:27` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:28` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:29` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:30` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:35` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:36` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:37` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:38` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:43` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:52` | `matchOrder` |
| `opex2spp/pool-abstraction-sketch-v0.spp:61` | `refundResting` |
