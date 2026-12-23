domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } table RACKS(Rack) { primarykey(Rack.code); } }
scope { local { openShelf; openRack; addBlock; rackAdd; bumpBlock; addThenBump; bumpThenDrop; bumpUnsaved; bumpThenBump; untouchedStale; rekeyBlock; showShelf; showRack; } }
