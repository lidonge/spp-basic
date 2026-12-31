# Upgrade notes

## TypeScript coordinated requests: in-flight marker

For coordinated domains, a TypeScript (ts-nest) app now stores the in-flight
request marker as `{"error":"REQUEST_IN_PROGRESS"}` instead of an empty value.
New apps read both forms. An app built with 26.12 reads the new marker as a
stored reply, so do not run 26.12 and 27.01 ts-nest instances against the same
request table, and drain in-flight requests before rolling back to 26.12.

## Short field declarations

The compiler now reports `SPP_LEGACY_SYNTAX` for `short` field types before
generating native, Spring or TypeScript code. Replace `quantum short count;`
with `quantum int count;` and use `int` for ordinary fields, including
nullable fields and fields declared with `business("...")`.
Short names such as `Entity Account short acct` and field names such as
`int short;` remain valid.

## Push group input nullability

Regenerate `push-groups.json` and the hosted units together, then deploy
them with the matching clients. The binary encoding uses a presence byte
for each nullable field. Mixing old and new layouts can misalign the
remaining fields.

Scalar inputs and fields of array elements now follow the same numeric
declaration. Missing `int?` and `long?` values keep their nulls,
so a missing value no longer competes with negative numbers in a maximum.
Plain decimal fields use the non-nullable layout and default to zero.
Optional decimals remain nullable. Only projections with incorrect
nullability flags change.

## Hosted push: absent optional numbers in arithmetic

A hosted push unit now reads an absent optional number (`decimal?`, `long?`, `int?`) as 0 wherever the same S++
reads it as 0 when it runs locally: as an operand of `+ - * / % ^`, after a unary sign, as an argument of a numeric
function or `.abs`, and on either side of a compound assignment (`p += input.extra`). Before, such a unit failed
with a `NullPointerException`. A plain copy of the optional value keeps its own rules (a copy into a field or local
that is not optional stores 0). `HostedLocalParityTest` runs the same `.spp` locally and hosted and compares the results.

## Hosted push units: SPI version 2

- The generator emits hosted SPI version 2: quantum values live in the QService space and every quantum move is one transfer by ordinal. A QService host refuses units generated for version 1: regenerate them.
- The APP keys `hosted.atomic.typedTransfers`, `hosted.atomic.coalesceCredits`, `hosted.entry.cells`, the quantum half of `hosted.rollback = reverse`, quantum columns of a `bind Type rows` binding and static-book slot words no longer change quantum code. They are still read and their preconditions checked; each one that is set warns `PUSH_APP_KEY_NO_EFFECT`. Any performance figure quoted for them is void until it is measured again.
- A 128-bit quantum value is read with one `call.quantumWide` into the command's scratch (`call.wideScratch()`), never as two reads. A transfer whose amount needs more than 128 bits reads both values once and is refused (`DECIMAL_OVERFLOW` when a result leaves its precision, else `HOSTED_GROUP_TOTAL_LIMIT`).
- Generated rows report each quantum slot's position layout (`quantumDigits`); the host opens positions with it. Both QService engines (generic and fast) run SPI 2 units against the replica's space.
- New generation refusals (`PUSH_GROUP_CODEGEN_UNSUPPORTED`): a quantum transfer between two scales (every unit), and an `int` or `short` quantum field moved at entry in a unit with split entry. A `quantum long` field moved at entry is now accepted.

## Quantum update unit tests on Spring and TypeScript

Spring and TypeScript now check quantum updates the same way as native,
including updates with a single transfer. Existing unit tests can fail if
they supply a nonzero opening balance, transfer a negative amount, or use
the same stored row in two roles so that balance ownership is ambiguous.
A balance assertion after an update now sees the opening balance plus the
net movement across all transfer legs. Review fixtures and assertions that
previously relied on the opening balance remaining unchanged.

## Native HTTP replies with Date arrays

Native now writes each non-null `Date[]` element as an ISO calendar date
string. For example, `[[2026,3,4],null]` becomes `["2026-03-04",null]`.
Update clients that unpacked each date as three numbers. Null elements
keep their positions.

A null element in a participant array in a request yields HTTP 400
(`MALFORMED_REQUEST`), even when the application maps a business
rejection of that name to another status. The mapping still applies to
business checks. This input rule does not apply to stored rows or provider
data.
