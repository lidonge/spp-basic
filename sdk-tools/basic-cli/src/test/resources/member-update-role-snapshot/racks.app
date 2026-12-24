domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
// The member table without a version column (APP concurrency: snapshot, A-370): the played-role write-back must not leave a stale mirror row.
tables roles { table SPP_BLOCK(Block) { concurrency: snapshot; primarykey(Block.blockNo); } }
play Slot by racks.Shelf { code = code; revs = revs; blocks = blocks; }
scope { local { openShelf; addBlock; bumpSlot; bumpBlock; showShelf; } }
