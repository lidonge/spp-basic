domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } table RACKS(Rack) { primarykey(Rack.code); } }
// The member key is the primary key blockNo, the order key is pos: changing blockNo is not an order-key assignment
// (ORDER_KEY_ASSIGNED), so the runtime refusal of a changed member key (A-1223-mwb Q1, MEMBER_KEY_CHANGED) is reached.
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
scope { local { openShelf; openRack; addBlock; rackAdd; bumpBlock; addThenBump; bumpThenDrop; bumpUnsaved; bumpThenBump; untouchedStale; rekeyBlock; showShelf; showRack; } }
