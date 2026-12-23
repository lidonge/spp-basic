# RESIDENT_SOURCE_MISSING

## Rule

In an explicit APP schedule (`schedule <service>(<participants>) after <trigger>;`) a participant that is not a trigger parameter, and whose type has a primary key and a quantum field, is a resident instance. Its source must be declared with `group value <Group> <Type> on <Owner>.<key>;`, where `<Owner>` is the type of exactly one trigger parameter and `<key>` is its single primary key. The rule and the error are the same with and without a push group. There is no implicit lookup by type, and such a participant is never created fresh.

## Example

```spp
Role Group { int ordinary; }
Role Reserve { String id; quantum decimal(24,0) amount; }
quantum update record(Group group) { group.ordinary = 1; }
quantum update round(Group group, Reserve reserve) { if (reserve.amount == 0) { group.ordinary += 1; } }
```

```app
primary { Group.ordinary; Reserve.id; }
push group Book services record, round;
schedule round(group, reserve) after record;   // RESIDENT_SOURCE_MISSING: reserve has no source
group value Book Reserve on Group.ordinary;    // the fix: the Reserve of this Group's ordinary
```

Without a push group the line names a local group (any name that is not a push group), for example `group value Local Reserve on Group.ordinary;`.

The message fills `<Owner>.<key>` only when the trigger has exactly one candidate owner (a parameter that appears once and whose type has a single primary key). With several candidates it lists them and the business chooses; with none, the trigger service has no parameter that can own the resident, and an APP line cannot fix it.

Migration: the earlier implicit form (a keyed quantum participant in a push group without `group value`) took the only instance of the type. Add the `group value` line the message names.
