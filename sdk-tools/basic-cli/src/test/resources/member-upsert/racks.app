domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
tables entities { table CRATES(Crate) { primarykey(Crate.code); } }
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
scope { local {
    persist shelf upsert keys (code) saveShelf;
    persist shelf insertIfAbsent keys (code) ensureShelf;
    persist shelf update keys (code) storeShelf;
    persist crate upsert keys (code) saveCrate;
    openShelf; addBlock; bumpSaved; bumpEnsured; bumpStored; showShelf; saveNew; createSaved; bumpThenFail; openCrate; addItem; bumpCrate; showCrate; saveNewCrate;
} }
