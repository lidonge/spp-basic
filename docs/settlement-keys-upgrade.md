# Upgrading applications that use settlement keys

**Stop accepting new requests and drain all in-flight requests, retries and pending reversals before upgrading.** Resolve uncertain outcomes and reconcile any suspected duplicate or missing transfers against the journal. Upgrade all callers and receivers together before resuming traffic. Rolling upgrades are unsupported. Follow the same drain procedure before a rollback. Do not automatically resubmit a request from the previous version.

## Which requests can book again?

The native runtime now retains the service and occurrence of every recognized incoming domain call, including the first call. A local branch that enters another request serial also retains its position. A single call or branch can therefore change keys even if it never collided with another one.

| Request path | Effect of retrying across the upgrade |
|---|---|
| Local root with no incoming call or enclosing branch | The ordinary first key stays the same. Later local roots still take successive numbers. Replay requires the same request facts. |
| First call to a service, including a single hop | The first outgoing request serial stays the same. The receiver's first settlement changes from `R` to `R#shop.pay/#0@#0` for a call to `shop.pay`. If the call runs again, a previous success can book again. |
| Two services on one peer forward to the same service | Each forwarded request now includes the first service in its serial. A retry can execute downstream again and book an earlier success a second time. |
| Two domains call the same downstream service | Each path now has its own downstream request serial and settlement key, even when both callers share an identity. Retrying either path can book again. |
| Parallel branches enter the same inner serial | The first settlements now use `INNER#0~#0` and `INNER#1~#0`. A retry can book again even if only one branch ran. A new entry from the same position continues its count. |
| A serial entered through another serial | Each level entered from an intermediate serial names it in parentheses. `OUTER` entering `MIDDLE` and then `INNER` gives `INNER#~(MIDDLE)~#0`, and from branch 0 of `MIDDLE` `INNER#~(MIDDLE)0~#0`, so entries through `MIDDLE` and `OTHER` no longer share a key. Calls and hosted pushes made inside `INNER` carry the same level. The characters `% ( ) ~ # @ / \ > :` of that serial are written as `%` and two hex digits. If the intermediate entry replaced an inherited call prefix, `@` and the escaped prefix follow the name. A retry can book again. |
| A chain calls back into its origin | The original local root keeps `R`. The callback through `mid.forward` gets `R#origin.back/mid.forward/#0@#0@#0`. Calls made after the callback also follow a different path from direct calls. The callback and downstream work can run again. |

A later call whose path already included every ancestor keeps its marker. If an ancestor was previously omitted, every downstream key can change, including those of later calls and hosted pushes.

An older receipt may represent either of two paths. Equal commands could return one receipt while moving funds only once. A different command under the same key could fail with `IDEMPOTENCY_PAYLOAD_MISMATCH`. Retrying after the upgrade can repeat a transfer that succeeded or execute a previously skipped transfer for the first time. The runtime cannot tell which path succeeded from that receipt alone.

## Keys and reversals

The first settlement command of a transaction context selects its key. Empty contexts take no number. The context reuses its key for resends and identifies the original transfer by that key during reversal. Without a request serial the native command uses the context id. A new attempt without a stable identity can execute again.

An ordinary first local settlement keeps its serial. For other keys, escape each `#` and `\` in the serial with a backslash, then append `#` and the occurrence marker. Examples include `R##1` for the second settling root, `R#0#0` for a directly bound branch and `A\#B##0` for serial `A#B`. These existing rules also apply when upgrading from versions that used the bare serial for every root. A changed branch or escaped key can repeat an earlier booking. A later root that was skipped can now book for the first time.

A reversal uses `<key>:reversal`. A trimmed serial ending in `:reversal` uses the encoded form even on its first local settlement, so `REQ:reversal` becomes `REQ:reversal##0`. If upgrading from a version that used the bare suffix, a retry can book again. Existing journal rows are left intact. If a reversal encounters a conflicting old forward receipt, it returns `BUSINESS_FAILED` with `QUANTUM_REVERSAL_RETRY_MISMATCH`. Review the affected rows manually.

The native JDBC journal in 26.12.5 wrote `REVERSE` receipts without a fingerprint of the original transaction. Retrying such a receipt after upgrading returns `BUSINESS_FAILED` with `QUANTUM_REVERSAL_RETRY_MISMATCH` because the journal cannot verify which transaction the receipt reversed. The reversal is already booked. **Do not resend it with a new key.** Check the original transaction against the journal.

Committed boundary payloads remain at version 1. They carry `settleKey` when it differs from the trace id. A reversal uses the stored key or, when the field is absent, the original trace id. Older readers that predate this field may reject such payloads. Community Spring and TypeScript applications settle in local database transactions and do not use these native keys.

## Length and retry limits

The local JDBC journal allows 128 characters for `namespace/key:reversal`. Allow one character for the slash and nine for `:reversal`. Count escapes, separators, intermediate serial names and the full path. For namespace `commerce` the encoded key can contain at most 110 characters. A longer path leaves less room for the serial.

A forward id `namespace/key` of 120 to 128 characters could fit the column in older releases while its reversal could not. The journal rejects it with `BUSINESS_FAILED` and `SETTLEMENT_KEY_TOO_LONG` before looking up a receipt or writing a transfer. Even a retry of a previously booked command can receive this error.

Within one version, preserve the service path, bind order, settlement order and original command facts, including the issue time. A skipped step can leave a later command using an earlier key. Matching facts can replay the earlier receipt and changed facts can cause `IDEMPOTENCY_PAYLOAD_MISMATCH`. A changed path can produce an unused key and book again, for example when `R#0#0` becomes `R#1#0`. Hosted push keys also depend on the occurrence path.
