domain items;
application itemsApp {
    environment testing {
        deploy items;
        transactions { mode: LOCAL; resource: inventoryDb; }
    }
}
tables entities {
    table ITEM_ROWS(Item) { primarykey(Item.id); }
    table RESERVATIONS(Reservation) {
        primarykey(Reservation.id);
        foreignkey(Reservation.item) references Item;
    }
}
scope { local {
    at resource(inventoryDb) persist item update keys (id) storeItem;
    at resource(inventoryDb) persist item delete keys (id) removeItem;
    replaceThenDelete;
} }
