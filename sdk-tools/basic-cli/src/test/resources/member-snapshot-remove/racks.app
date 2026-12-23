domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
// The member table without a version column: APP concurrency: snapshot is an explicit per-table key (A-370).
tables roles { table SPP_BLOCK(Block) { concurrency: snapshot; primarykey(Block.blockNo); } }
scope { local { openShelf; addBlock; showShelf; bumpBlock; removeBlock; } }
