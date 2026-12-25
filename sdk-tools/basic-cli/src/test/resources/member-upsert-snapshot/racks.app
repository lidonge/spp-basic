domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
// An owner table without a version column: its upsert learns from the row it finds whether it inserted the owner.
tables entities { table BINS(Bin) { concurrency: snapshot; primarykey(Bin.code); } }
// The member table without a version column: APP concurrency: snapshot is an explicit per-table key.
tables roles { table SPP_BLOCK(Block) { concurrency: snapshot; primarykey(Block.blockNo); } }
scope { local {
    persist shelf upsert keys (code) saveShelf;
    persist bin upsert keys (code) saveBin;
    openShelf; addBlock; bumpSaved; bumpBlock; showShelf; saveNew; saveNewThenFail; saveNewBin; openBin; addSlot; showBin;
} }
