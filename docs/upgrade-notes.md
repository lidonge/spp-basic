# Upgrade notes

## Quantum update unit tests on Spring and TypeScript

Spring and TypeScript now check quantum updates the same way as native,
including updates with a single transfer. Existing unit tests can fail if
they supply a nonzero opening balance, transfer a negative amount, or use
the same stored row in two roles so that balance ownership is ambiguous.
A balance assertion after an update now sees the opening balance plus the
net movement across all transfer legs. Review fixtures and assertions that
previously relied on the opening balance remaining unchanged.
