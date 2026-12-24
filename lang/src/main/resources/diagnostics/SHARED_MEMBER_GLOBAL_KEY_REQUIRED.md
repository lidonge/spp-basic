# SHARED_MEMBER_GLOBAL_KEY_REQUIRED

**What happened:** A member was added to a second stored array while it was still in the first one, and its key is
only unique within one array of one owner.

```
Hold is added to Account.holds and Schedule.queue at once. A member in two arrays at once needs a system-wide key:
add number(Hold.eventNo, "P") on the service that appends it, or an APP key.
```

**Why:** `Hold[] holds ordered by eventNo unique` makes `eventNo` unique within that array of one owner, as a price
level is unique within one side of one book: two owners, or two arrays of one owner, may use the same key. The default
member table therefore identifies a member row by its array and owner plus the key. A member in two arrays at once
would have two owners, so its row has no single identity.

**How to fix (pick one):**

1. Give the member a system-wide key: `number(Hold.eventNo, "P")` on the service that appends it (the key is then
   allocated by the system when the member is added, and identifies the row alone).
2. Declare an APP key for the member type: an APP table with a primary key (`table HOLDS(Hold) { primarykey(Hold.eventNo); }`)
   or APP `primarykey(Hold.eventNo)`. The key must then be unique across all owners.

**Not an error:** moving a member, that is removing it from one array and adding it to another in the same body
(`holds -= h; released += h;` or `released += h; holds -= h;`), on every path. Its quantum values must be zero when it
is removed, as for any removal. Adding a new member to one array on one branch and to another array on another branch
is not an error either.

**At commit:** a case the compiler cannot see (one service adds the member to one array, a later service adds the same
member to another) is refused when the transaction commits, with `MEMBER_SHARED_WITHOUT_GLOBAL_KEY`, and the whole
transaction rolls back.
