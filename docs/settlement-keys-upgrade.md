# Settlement keys of several roots in one request: upgrade note

A request can hold more than one transaction context that settles on its own:
several root blocks, a NESTED block inside its root, roots in parallel branches,
or roots of a nested entry with another serial. Before this change every one of
them settled under the request serial, so a settlement service took the second
settlement for a replay of the first (same payload: the old receipt came back
and the transfer was dropped; different payload: `IDEMPOTENCY_PAYLOAD_MISMATCH`).

## The key

`TransactionContext.getSettleKey(namespace)` gives the request key a context
settles under, and its reversal names. It is drawn when the first settlement
command of the context is built, then kept for every resend and for the
reversal; a context that settles nothing draws nothing.

- Without a request serial: the context id, as before.
- With a serial `s`: the occurrence marker `m` of this settlement in the request
  attempt (`BusinessTraceContext.nextSettlementOccurrence(namespace)`).
  - `m` is `#0` (the first settlement of the request at that namespace, on the
    root path) and `s` holds neither `#` nor `\`: the key is `s`, unchanged.
  - Otherwise: `s` with every `#` and `\` escaped by `\`, then `#`, then `m`,
    for example `REQ-1##1` (second root), `REQ-1#0#0` (first root of the first
    parallel branch), `A\#B##0` (serial `A#B`). The first unescaped `#` ends the
    serial, so two different (serial, marker) pairs never share a key, and no
    such key equals a bare serial.

`getTraceId()` keeps its meaning (the serial, else the context id). The new
method is meant for the settlement adapters of the runtime.

## Which keys change

Keys stay the same for every request whose first settling context is on the
root path and whose serial holds no `#` or `\`. That includes a request whose
only settling root comes after contexts that settle nothing (LOCAL blocks
without quantum, empty boundaries). Keys change for:

- the second and later settling contexts of a request at one namespace: these
  collided before;
- a root that settles inside a parallel branch (marker `0#0`, `1#0`, ...), even
  when it is the only one;
- every settlement of a serial that contains `#` or `\`.

A request that was started before the upgrade and retried after it:

- Shapes whose key does not change (the first settling context is on the root
  path and the serial holds neither `#` nor `\`): the retry uses the same key
  and is replayed as usual. This is safe.
- A root in a parallel branch (even the only one), or a serial that contains
  `#` or `\`: the request was booked under the old key, the retry uses the new
  key and books again. The runtime cannot detect this. Let in-flight retries of
  requests of these shapes finish before the upgrade.
- The second and later settlement at the same namespace: before the upgrade it
  was never booked (it was dropped as a replay, or failed with
  `IDEMPOTENCY_PAYLOAD_MISMATCH`). After the upgrade the retry books it for the
  first time. That is a first booking, not a duplicate.

## Serials that end in `:reversal`

The reversal of a settlement is booked under `<key>:reversal`. A forward
settlement whose request serial (after trimming) itself ends in `:reversal`
could therefore take the key of another transfer's reversal. Such a serial now
settles under the escaped form even for its first settlement: `REQ:reversal`
becomes `REQ:reversal##0`. Serials that do not end in `:reversal` keep their
keys.

- Affected: requests whose serial ends in `:reversal`, started before the
  upgrade and retried after it. The retry uses the new key and books again; let
  such in-flight requests finish before the upgrade.
- Old data: a journal that already holds a forward receipt under such a key
  collided with a reversal of another transfer. The journal is not rewritten.
  A reversal that finds the old colliding receipt now answers
  `BUSINESS_FAILED` with `QUANTUM_REVERSAL_RETRY_MISMATCH` instead of returning
  that receipt. Check these rows by hand; nothing is reversed automatically.
- Callers: a REVERSE of a normal request is unchanged. The community Spring and
  TS targets use local database transactions and have no such key.

## Committed boundary payloads

The payload of a committed boundary (kept for a later reversal) gains an
optional `settleKey` field, written only when the key is not the trace id. The
payload version stays 1. A payload without the field (every payload written
before, and every payload of an unchanged key) reverses under the trace id as
before. A node older than this change cannot read a payload that carries the
field: during a rolling upgrade such a payload can be reversed only on upgraded
nodes. Before rolling back, let pending reversals of those payloads complete.

## Length

The local JDBC journal stores `namespace/key` and `namespace/key:reversal` in a
`varchar(128)` column. A settlement whose reversal id would be longer is refused
before anything is written: `BUSINESS_FAILED`, reason `SETTLEMENT_KEY_TOO_LONG`.
The longest bare serial that fits is `128 - len(namespace) - 1 - 9`. A key with
a marker is longer by the escapes, one `#` and the marker (3 characters for
`#n` with n < 10).

This is a change of behaviour: a key whose `namespace/key` length is 120 to 128
used to settle (it only could not be reversed) and is now rejected. A retry of
a request of that length that was booked before the upgrade gets
`SETTLEMENT_KEY_TOO_LONG`, not a replay: the length check runs before the
lookup of the earlier booking.

## Nested entries and inbound calls

Occurrence markers number per request attempt. A second entry of the same other
serial from the same position (`execute(OUTER){ execute(INNER); execute(INNER) }`)
now continues the count of the first entry instead of restarting it. A peer
that serves the second call of one service in a request (its request serial
ends in a marker other than `#0`) prefixes every marker of that call with
`service/marker@`. First entries and first calls keep the markers they had.

For settlements only, the marker includes the enclosing branch paths and
intermediate serials, from outermost to innermost. The first settlement of
`INNER` entered directly from branch 0 of `OUTER` uses `INNER#0>#0`. Entering
directly from the root uses `INNER`. Entering `MIDDLE` from that root and then
`INNER` from branch 0 of `MIDDLE` uses `INNER#6:MIDDLE>0>#0`. Even when both
entries are at their roots, the intermediate serial gives `INNER#6:MIDDLE>#0`.
The length before each intermediate serial counts Java UTF-16 code units, so
separators inside a serial cannot stand for another level. If an entry replaces
an inherited call prefix, the intermediate prefix is recorded as `@length:prefix>`.
Binding order determines the keys even when the branches finish in a different order.

**Before upgrading**, drain retries that enter another serial from a bound
branch or through an intermediate serial, even if only one branch or entry
settles. A booking under an earlier key could otherwise book again. Include
the extra path and serial text when checking the journal length limit above.
Stored reversal keys and the occurrence markers sent with domain calls retain
their existing format.

A repeated attempt on the same path derives the same keys. A resend of the
original settlement command also retains its request time. A new context can
have a different request time, which the journal checks as part of the payload.

These cases can still share a key.

- two different services of one peer, each called once in a request;
- two different domains that each call the same third domain for the first
  time;
- a call chain that returns to the origin domain.

In each of these the effect of the second occurrence is dropped as a replay when
its payload equals the first, and it fails with `IDEMPOTENCY_PAYLOAD_MISMATCH`
when it differs. Telling these apart would change markers of shapes that do not
collide today.

## A limit of occurrence keys

Keys follow the order of settlements in the attempt. When a retried request
takes another path, one of two things happens.

- A later root takes the number of an earlier one on the same path (a block
  skipped this time): a different payload fails with
  `IDEMPOTENCY_PAYLOAD_MISMATCH` and nothing is booked twice; an identical
  payload is answered as a replay. "Nothing is booked twice" holds only for this
  shift of occurrences along the same path.
- The branch or the entry position changes (the retry binds one branch more or
  fewer before the root): the root gets a key that was never used and books
  again. For example the key `REQ-S#0#0` becomes `REQ-S#1#0`.

Hosted push keys behave the same way.
