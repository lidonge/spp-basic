# SPP_UNUSED_PARTICIPANT

## Rule

A participant declared by an implemented service has no use in its body.

## Review rationale

Review all callers before removing a parameter from its signature.

## Examples

Wrong

```spp
Role Spare short spare;
take Item as Spare;
atomic calculate clear(Item, Spare) { item.quantity = 0; }
```

Right

```spp
atomic calculate clear(Item) { item.quantity = 0; }
```
