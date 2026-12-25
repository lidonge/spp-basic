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
  attempt (`BusinessTraceContext.nextOccurrence("settle:" + namespace)`).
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

A request that was retried across the upgrade under the old key and is retried
again under a new one settles again. Let in-flight retries of requests of the
changed shapes finish before the upgrade.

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

## Nested entries and inbound calls

Occurrence markers number per request attempt. A second entry of the same other
serial from the same position (`execute(OUTER){ execute(INNER); execute(INNER) }`)
now continues the count of the first entry instead of restarting it. A peer
that serves the second call of one service in a request (its request serial
ends in a marker other than `#0`) prefixes every marker of that call with
`service/marker@`. First entries and first calls keep the markers they had.
Not separated: two parallel branches that each enter the same other serial for
the first time; two different services of one peer, each called once in a
request; two different domains that each call the same third domain for the
first time. Telling these apart would change markers of shapes that do not
collide today.

## A limit of occurrence keys

Keys follow the order of settlements in the attempt. When a retried request
takes another path (a block skipped this time), a later root takes the number
of an earlier one: a different payload fails with
`IDEMPOTENCY_PAYLOAD_MISMATCH` (nothing is booked twice); an identical payload
is answered as a replay. Hosted push keys behave the same way.
