# STORED_COLLECTION_NESTED_OWNER_UNSUPPORTED

**What happened:** A stored collection belongs to a type whose own key is unique only within one array of one owner.

```
BookQueue.items belongs to BookQueue, whose key is unique only within one array of one owner.
```

**Why:** `BookQueue[] bids ordered by price unique` makes `price` unique within one side of one book. The default
storage of a collection of a `BookQueue` keys its links by the owner's key; with only the price, the same price level of
two books (or of the buy and sell side of one book) would share one collection. The default layout does not carry the
owner's full identity (its array and owner), so this case is refused rather than stored under the price alone.

**How to fix (pick one):**

1. Give the owning member type a system-wide key: `number(BookQueue.levelNo, "P")` on the service that appends it, or
   an APP key (an APP table with a primary key, or APP `primarykey(...)`).
2. Bind the collection in the APP (`bind BookQueue.items implementation "..."`), so it is not stored in the default
   member tables.

**Known limitation:** a nested collection of an owner-scoped member is not stored by the default layout.
