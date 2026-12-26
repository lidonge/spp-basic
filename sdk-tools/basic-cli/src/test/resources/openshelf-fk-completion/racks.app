domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities {
    table RACKS(Rack) { primarykey(Rack.site, Rack.zone); }
    table SHELVES(Shelf) { primarykey(Shelf.rack); foreignkey(Shelf.rack) references Rack; }
}
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
scope { local { openRack; openShelf; addBlock; showShelf; } }
