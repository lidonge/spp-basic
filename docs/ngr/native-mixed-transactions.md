# Native mixed transactions

Defect NGR mixed transactions, revision 1. This implements [EXT-4, revision 1](../../EXTENSION-CONTRACTS.md#ext-4-transaction-stages-and-optional-scheduling).

The native emitter used to report `NGR_TRANSACTION_FORM_UNSUPPORTED` when a conditional ordinary write preceded a quantum update. The smallest failing block has the form `transaction { if (v.write) { save(v); } change(v); }` with an AT repository update and a quantum transfer.

The generated plan collects transfers in one quantum stage. The final AT stage executes prepared ordinary writes and conditional statements on one JDBC transaction. The ordinary branch stays guarded. A branch inside a quantum service remains part of that service. Independent boundaries keep their existing planning rules.

A remote store can implement `QuantumStageStore` to coordinate the pair. The store opens newly created positions used by the transfer at zero, posts one bounded group, and retains its immutable receipt. The AT transaction records its commit evidence in the application journal on the same connection as the writes. The store owns ordered membership edits through `QuantumMemberStore`.

* A refused group never starts the AT stage.
* A definite AT rollback reverses the posted group, including its membership edits.
* An uncertain commit requires recovery. Before accepting work, the store checks the group outcome and the application's durable commit evidence. It must preserve a witnessed commit and avoid reversing an unresolved outcome.

## Verification

Run `StagedLocalTxGenerationTest` in the generator module. It compiles the emitted Java and checks stage order, nested branches and multiple transfers. A store implementation must also test refusal, rollback after a real JDBC write, and recovery on both sides of the JDBC commit. Test the same application with and without a remote store. Check restored balances and membership by reading the store.
