# Upgrade notes

## Short field declarations

The compiler now reports `SPP_LEGACY_SYNTAX` for `short` field types before
generating native, Spring or TypeScript code. Replace `quantum short count;`
with `quantum int count;` and use `int` for ordinary fields, including
nullable fields and fields declared with `business("...")`.
Short names such as `Entity Account short acct` and field names such as
`int short;` remain valid.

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
