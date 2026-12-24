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
scope { local { openShelf; addBlock; localRead; localLast; matchedRead; checkRead; localWrite; matchedWrite; assignedRead; guardedRead; equalsRead; wholeRead; chainRead; loopRead; atRead; showShelf; } }
