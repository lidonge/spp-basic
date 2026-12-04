# Calculate pushdown

An APP can declare a bounded calculate against a repository.

```app
pushdown matchOrder to orderPool;
```

The declaration applies the OPEX2SPP V0.9 R3 checks in every PHY profile. A
LOCAL JDBC profile still runs generated Java. Its checked calculate uses the
same decimal bounds as the interpreter. Ordinary calculates retain their
existing numeric behavior.

The calculate must have a locked pool query in its calling transaction. A
collection query uses a literal `first N` and an ordered index. A single-row
query binds all columns of the primary key or a named unique index with
equality. Pool members and new pool rows are persisted
through the same repository. The compiler reports source-linked
`SPP_PUSHDOWN_*` errors for invalid declarations, expressions, storage or costs.

Generation writes content-addressed `spp-calc/1` and `spp-pool/1` JSON under
`META-INF/spp/`, or `META-INF/spp/domains/<domain>/` for domain catalogs.
`calcs.properties` and `pools.properties` index the SHA-256 of the canonical
bytes. A reference has the form `name#sha256hex`.

```sh
spp-basic calc deploy --source src/main/spp --url https://qservice.example
```

The CLI checks `GET /capabilities` for `HOSTED_CALCULATE`, `spp-calc/1`, and
the host's `maxPoolRead`, `maxSteps` and `maxLegs`. It sends the required
pool descriptions to `POST /pool` before sending calculations to
`POST /calculate`. Referenced prefab versions use the existing
`spp-basic prefab deploy` command. HTTP requires the development flag
`--insecure`. HTTPS supports `--token-file`.

The Basic profile checks at most 256 pool rows, 65,536 executed statements and
4,096 transfer legs per invocation. A transfer between distinct positions
counts as two legs. Decimal intermediates are bounded to precision 100 and
absolute scale 100. A fixed-scale conversion may drop trailing zeroes.
An S++ integer in a pushdown uses `long` and is encoded as a decimal string
with a signed 64-bit range. Fractional values and values outside the range
are rejected when converted to integers. A failed `require` aborts the
transaction with its declared rejection code.
Storage or intermediate overflow returns `OVERFLOW`, an inexact transfer
amount returns `QUANTUM_AMOUNT_SCALE`, and a step or leg overrun returns
`QUANTUM_BUDGET_EXCEEDED`.

`calc-engine` operates on locked input rows and returns projected parameters
and net quantum changes. The hosted transaction implementation supplies pool
locking, identity resolution, bounds and atomic commit. QService routing and
the hosted pool implementation belong to OPEX2SPP R4.
