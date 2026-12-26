domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
play Slot by racks.Shelf { code = code; revs = revs; blocks = blocks; }
scope { local {
    persist slot update keys (code) storeSlot;
    openShelf; addBlock; bumpStored; dropThenBump; noteThenBump; showShelf;
} }
