domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } table RACKS(Rack) { primarykey(Rack.code); } }
tables roles { table BLOCKS(Block) { primarykey(Block.blockNo); } }
scope { local { openShelf; openRack; addBlock; rackAdd; raceStale; showShelf; } }
