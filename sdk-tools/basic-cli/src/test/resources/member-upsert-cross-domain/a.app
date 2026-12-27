domain a;
application racksApp {
    environment develop {
        deploy a;
        deploy b;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
scope { local { openShelf; addBlock; showShelf; } }
