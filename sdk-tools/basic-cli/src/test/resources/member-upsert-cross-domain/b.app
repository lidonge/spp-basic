domain b;
transactions { default at resource localDatabase; }
play Slot by a.Shelf { code = code; blocks = blocks; }
scope { local {
    persist slot upsert keys (code) storeSlot;
    saveSlot;
} }
