domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
play Slot by racks.Shelf { code = code; revs = revs; blocks = blocks; }
scope { local { openShelf; addBlock; bumpSlot; rekeySlot; showShelf; } }
