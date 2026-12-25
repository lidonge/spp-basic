domain racks;
application racksApp {
    environment develop {
        deploy racks;
    }
}
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
tables contracts { table TICKETS(Ticket) { primarykey(Ticket.code); } }
scope { local {
    saga resource(stock) updateShelf;
    saga resource(tickets) persist ticket insert keys (code) addTicket;
    openShelf; addBlock; openTicket; bumpThenFail; addThenFail; bumpFailThenBump; showShelf;
} }
