domain keys;
application keysApp { environment develop { deploy keys; transactions { mode: LOCAL; resource: keysResource; } } }
tables entities {
    table MEMBERS(Member) { primarykey(Member.memberNo); }
    table STORES(Store) { primarykey(Store.storeNo); }
}
tables roles {
    table BASKETS(Basket) { primarykey(Basket.member); foreignkey(Basket.member) references Member; }
    table LOCKERS(Locker) { primarykey(Locker.store); foreignkey(Locker.store) references Store; }
    table BINS(Bin) { primarykey(Bin.member, Bin.memberMemberNo); foreignkey(Bin.member) references Member; }
    table SHELVES(Shelf) { primarykey(Shelf.aisle, Shelf.member); foreignkey(Shelf.member) references Member; }
}
scope { local { at resource(keysResource) updateBasket; at resource(keysResource) insertBasket; openBasket; joinMember; openStore; openLocker; readBin; readBasket; renameBasket; showBasket; readLocker; readShelf; } }
web { expose joinMember; expose openStore; expose openLocker; expose readBasket; expose openBasket; expose readBin; expose renameBasket; expose showBasket; expose readLocker; expose readShelf; }
