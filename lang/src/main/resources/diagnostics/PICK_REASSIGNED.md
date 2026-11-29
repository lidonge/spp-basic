# PICK_REASSIGNED

## Rule

The local a `pick` declares is the element itself, not a copy. A transfer endpoint must stay a locked position, so the local cannot be assigned another value afterwards.

## Example

```spp
Slot source = pick slots by owner = slip.giver and kind = line.kind;
Slot other = pick slots by owner = slip.taker and kind = line.kind;
source = other;      // PICK_REASSIGNED
```

Pick again under another name, or keep the facts you need in a separate local.
