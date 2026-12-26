domain racks;
application racksApp {
    environment develop {
        deploy racks;
    }
}
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
// The member table without a version column: APP concurrency: snapshot (a mirror row carries its revision).
tables roles { table SPP_BLOCK(Block) { concurrency: snapshot; primarykey(Block.blockNo); } }
tables contracts { table TICKETS(Ticket) { primarykey(Ticket.code); } }
scope { local {
    saga resource(stock) updateShelf;
    saga resource(tickets) persist ticket insert keys (code) addTicket;
    openShelf; openTicket; addBlock; bumpBlock; bumpInShelfThenFail; showShelf;
} }
