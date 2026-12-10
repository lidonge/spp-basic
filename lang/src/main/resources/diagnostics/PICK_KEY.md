# PICK_KEY

## Rule

A `.one` key `field == expression` must name a scalar fact of the element (number, String, boolean, char or enum, not a quantum attribute), each field at most once, and the expression must compare with that field. A `null` key is refused: a key value that is null at run time matches no element.

## Example

```spp
Slot a = slots[kind == line.kind && owner == slip.giver].one;   // fine
Slot b = slots[absent == line.kind].one;                        // Slot has no field absent
Slot c = slots[kind == line.kind && kind == slip.giver].one;    // kind keyed twice
Slot d = slots[rank == line.kind].one;                          // a number is not a String
```

Several keys are joined with `and`; all of them must hold.
