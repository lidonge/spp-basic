domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); index byRevs(Shelf.revs); } }
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
scope { local {
    openShelf; openChecked; addBlock; takeBlock; showShelf; lookupShelf; lookupShelves;
    optional readShelves;
} }
