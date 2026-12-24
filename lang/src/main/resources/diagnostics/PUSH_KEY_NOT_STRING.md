# PUSH_KEY_NOT_STRING

## Rule

In a push group, both keys behind a `group value <Group> <Type> on <Owner>.<key>;` line must be `String`: the owner key `<Owner>.<key>` and the primary key of `<Type>`, the resident instance. QService looks the resident instance up by a String key only; a number key compiles locally but is rejected after the group is pushed (`PUSH_PARTICIPANT_NOT_FOUND`). A local group (a name that is not a push group) is not restricted.

## Example

```spp
Role Group { String book; int ordinary; }
Role Reserve { String id; quantum decimal(24,0) amount; }
```

Accepted: the primary key of `Group` is a String field.

```app
primary { Group.book; Reserve.id; }
push group Book services record, round;
schedule round(group, reserve) after record;
group value Book Reserve on Group.book;       // fine: String owner key, String resident key
```

Rejected: the primary key of `Group` is the `int` field, and the group has only this one `group value` line.

```app
primary { Group.ordinary; Reserve.id; }
push group Book services record, round;
schedule round(group, reserve) after record;
group value Book Reserve on Group.ordinary;   // PUSH_KEY_NOT_STRING: Group.ordinary is int
```

The fix is to key the owner and the resident by a String field (for example a code or an id), or to choose another trigger parameter with a String key as the owner. See also `RESIDENT_SOURCE_MISSING`.
