# PLAY_COLLECTION_FIELD_UNSUPPORTED

## Rule

A field-less role played from another domain (`play Role by owner.Type { .. }`) takes the player's facts, collections included. The generated consumer model names a collection's element type in the consumer domain, so a collection (`Member[] items`) whose element type the consumer domain does not declare cannot cross: it is not inherited, mapping it in the play is this error, and a calculate in the consumer domain that reads it gets this hint. When the consumer domain declares a type of the element's name, and for a play inside one domain, the collection is inherited as before.

A role that declares its own fields declares its collections itself, so their element types are always in its own domain; this rule does not apply to it.

## Example

```spp
domain a;
Entity Pocket { String account; quantum long balance; Block[] blocks ordered by blockNo unique; }
Role Block { String blockNo; quantum long blocked; }
```

```app
domain b;   // declares no Block
play Payer by a.Pocket { account = account; balance = balance; }   // fine: blocks is not inherited
play Payer by a.Pocket { account = account; blocks = blocks; }     // PLAY_COLLECTION_FIELD_UNSUPPORTED
```

Read or change the collection through a service of the owner domain (`a`), and pass the result across as plain facts.
