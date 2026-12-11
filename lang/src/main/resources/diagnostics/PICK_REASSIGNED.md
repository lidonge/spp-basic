# PICK_REASSIGNED

## Rule

The local a `.one` declares is the element itself, not a copy. A transfer endpoint must stay a locked position, so the local cannot be assigned another value afterwards.

## Example

```spp
Slot source = slots[owner == slip.giver && kind == line.kind].one;
Slot other = slots[owner == slip.taker && kind == line.kind].one;
source = other;      // PICK_REASSIGNED
```

Select again under another name, or keep the facts you need in a separate local.
