domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities {
    table SHELVES(Shelf) { primarykey(Shelf.code); }
    table CRATES(Crate) { concurrency: snapshot; primarykey(Crate.code); }
}
tables roles { table SPP_BLOCK(Block) { concurrency: snapshot; primarykey(Block.blockNo); } }
scope { local { openShelf; addBlock; showShelf; bumpBlock; removeBlock; openCrate; turnCrate; showCrate; } }
