domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } table SPP_TAG(Tag) { primarykey(Tag.tagNo); } }
scope { local { openShelf; addBlock; showShelf; } }
