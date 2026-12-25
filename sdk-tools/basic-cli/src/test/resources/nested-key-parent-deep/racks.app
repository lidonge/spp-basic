domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities {
    table OWNERS(Owner) { primarykey(Owner.id, Owner.region); }
    table RACKS(Rack) { primarykey(Rack.owner, Rack.zone); foreignkey(Rack.owner) references Owner; }
    table SHELVES(Shelf) { primarykey(Shelf.rack); foreignkey(Shelf.rack) references Rack; }
}
scope { local { openOwner; openRack; openShelf; showShelf; } }
