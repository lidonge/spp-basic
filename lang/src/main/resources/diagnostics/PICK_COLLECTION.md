# PICK_COLLECTION

## Rule

`pick` takes one element out of a one-dimensional participant collection, and the local it declares has the element type of that collection. The source named after `pick` is not such a collection, or the declared type is not the element type.

## Example

```spp
calculate mark(Slip slip, Slot[] slots) {
    for (Line line : slip.lines) {
        Slot held = pick slots by kind = line.kind;       // fine: Slot elements of a Slot[] parameter
        Slot bad = pick slip by kind = line.kind;         // slip is not a collection
        Line wrong = pick slots by kind = line.kind;      // slots holds Slot, not Line
    }
}
```

Name a participant collection (a parameter, or a collection fact such as `slip.held`) and declare the local with its element type. Only a collection that is a participant parameter yields a quantum transfer endpoint; an element of any other collection is refused there by `SPP_QUANTUM_LOOP_ENDPOINT`.
