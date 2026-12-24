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
scope { local {
    persist shelf upsert keys (code) saveShelf;
    persist shelf insertIfAbsent keys (code) ensureShelf;
    persist shelf update keys (code) storeShelf;
    openShelf; addBlock; bumpSaved; bumpEnsured; bumpStored; showShelf;
} }
