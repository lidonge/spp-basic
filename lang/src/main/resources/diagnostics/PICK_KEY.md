# PICK_KEY

## Rule

A `pick` key `field = expression` must name a scalar fact of the element (number, String, boolean, char or enum, not a quantum attribute), each field at most once, and the expression must compare with that field. A `null` key is refused: a key value that is null at run time matches no element.

## Example

```spp
Slot a = pick slots by kind = line.kind and owner = slip.giver;   // fine
Slot b = pick slots by absent = line.kind;                        // Slot has no field absent
Slot c = pick slots by kind = line.kind and kind = slip.giver;    // kind keyed twice
Slot d = pick slots by rank = line.kind;                          // a number is not a String
```

Several keys are joined with `and`; all of them must hold.
