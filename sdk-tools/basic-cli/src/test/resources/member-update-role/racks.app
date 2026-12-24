domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
// The member key is the primary key blockNo, the order key is pos: changing blockNo is not an order-key assignment
// (ORDER_KEY_ASSIGNED), so the runtime refusal of a changed member key (A-1223-mwb Q1, MEMBER_KEY_CHANGED) is reached.
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
play Slot by racks.Shelf { code = code; revs = revs; blocks = blocks; }
scope { local { openShelf; addBlock; bumpSlot; rekeySlot; showShelf; } }
