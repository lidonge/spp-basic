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
    at resource(localDatabase) persist shelf insert keys (code) storeNew;
    at resource(localDatabase) persist shelf insertIfAbsent keys (code) storeOnce;
    openPersist; openOnce; showShelf;
} }
