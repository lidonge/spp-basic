# Local scenario idempotency

Defect LOCAL-ORDER-1, baseline def07779. Extension contracts revision 1,
CORE-1 and EXT-2. At that revision the native target could dispatch the
same explicitly keyed scenario twice without the optional transport
provider. Spring required a technical HTTP header and direct service
calls bypassed the HTTP policy.

Use the APP `idempotency key` modifier for an operation with a stable
business identifier. The native, Spring MyBatis and Nest targets check
the key once on entry, before the first read and outside source transactions.
The generated calls use typed accessors. No technical HTTP header is required.

```spp
@idempotencyResult(onDuplicate="ALREADY_RECEIVED") { receive; }
scope { local {
    idempotency key(delivery.reference) facts(delivery.units) window 3 days receive;
} }
```

The first accepted delivery changes stock. Reusing its reference returns
`ALREADY_RECEIVED`, even if the submitted quantity changes. The key fields
alone establish identity. The facts list remains descriptive. A blank or
missing key returns `REQUEST_KEY_REQUIRED`. The default duplicate code is
`REQUEST_DUPLICATE`. Use `onDuplicate="success"` for an acknowledgement
without running the operation again. This policy returns a result code,
without replaying the full original payload. The separate `duplicate key`
UI policy and optional transport request provider retain their own contracts.

By default each operation has its own domain-qualified group and action.
The optional APP annotation accepts the following settings.

| Setting | Effect |
| --- | --- |
| group | Share a key namespace within a domain. |
| partition | Isolate keys by an additional input field, for example an owner. |
| action | Identify one operation in a group. Aliases may share an action. |
| previous | Populate a String field with the last completed, unexpired action in the group, or null. The caller's value is overwritten. |
| applied | Remember an accepted operation only when this boolean result field is true. Use this for successful no-ops. |
| onDuplicate | Return a specific rejection code or acknowledge success. |

## Local storage and recovery

The Java targets use an independent auto-commit JDBC connection to create
and maintain `SPP_ORDER_KEYS`. Nest generates the table in `schema.sql`
and uses PostgreSQL statements outside the scenario transactions.
Spring projects using this feature depend on
the matching appframe and JDK 25. Use a persistent database for restart
recovery. The table stores a digest of the length-delimited key, an operation,
a deadline and an ordinal. The Java runtime caches up to 1,024 completed
receipts per data source. Eviction is safe because completion reaches JDBC
before publication. Nest reads completed receipts from PostgreSQL.

The window starts at first admission on the server clock. It defaults to
the APP request retention or three days. Use a window at least as long as
the business retention period. A known key past its deadline returns
`REQUEST_EXPIRED` and cannot be reused. Receipts remain in storage to
enforce this rule. Plan storage accordingly.

The pending slot serializes actions on a key. An unresolved slot returns
`REQUEST_RECOVERY_REQUIRED`. Reconcile it against committed business effects
before any manual intervention. There is no automatic takeover, even after
the deadline. Business checks should precede all committed writes. A check
rejection or an explicit no-op releases the slot. An unexpected interruption
can leave the slot pending. The local protocol preserves the source commit
boundaries, including any gap between a commit and receipt completion.

## Reproduction

Use [the warehouse fixture](../sdk-tools/basic-cli/src/test/resources/order-key)
with the native generator, Spring MyBatis build and Nest build. Run its single
`.spptest` suite on each target. It checks the duplicate result and the
stored quantities after the duplicate and a subsequent distinct delivery.
`OrderKeyTargetTest` checks both generators and `LocalOrderKeysTest` checks
the window, cold lookup, ambiguous outcomes and related operations.
