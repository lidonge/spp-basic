# SPP_REDUNDANT_FIELD_COPY

## Rule

Five or more consecutive `=` assignments copy identically named fields from
one participant to another. Each run in a statement block produces one warning
at its first assignment. Strict redundancy checking treats it as an error.

## Another role of the same facts

This calculation encodes a role mapping as a sequence of assignments.

```spp
Entity Account { String accountNumber; String currency; String status; int balance; int cycle; }
Role Summary { String accountNumber; String currency; String status; int balance; int cycle; }
atomic calculate project(Account, Summary) {
    summary.accountNumber = account.accountNumber;
    summary.currency = account.currency;
    summary.status = account.status;
    summary.balance = account.balance;
    summary.cycle = account.cycle;
}
```

Declare the mapping and let the account play `Summary` at the calls that consume
it. Remove the copy service and update those calls together.

```spp
take Account as Summary { mapsame; }
```

For a partial mapping or different field names, declare only the projected
facts on the role and map them explicitly. The role field goes on the left.

```spp
Role AccountLabel { String number; String currency; }
take Account as AccountLabel {
    String number = accountNumber;
    String currency = currency;
}
```

## Historical image

Capture the source before its mutation when its old value must survive. An APP
scope item such as the following saves the existing service argument to the
configured snapshot repository, keyed here by `account.accountNumber`.

```app
snapshot(before, account.accountNumber) using accountHistory changeAccount;
```

For an ordinary table-backed role, APP table `snapshot` marks facts that must
be stored with the role. For example, a captured `Summary.balance` can be stored
in its own table with `snapshot(Summary.balance);`. A named APP `persist`
binding writes the image participant supplied to that service.

```app
persist image insert keys (accountNumber, cycle) insertSummaryImage;
```

Verify the capture point, key, storage shape, and read or restore path before
changing an existing image flow. `take` by itself declares a mapping and
executes no capture.
