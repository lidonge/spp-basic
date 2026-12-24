domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table ACCOUNTS(Account) { primarykey(Account.code); } table SHELVES(Shelf) { primarykey(Shelf.code); } }
scope { local { openAccount; openShelf; addBlock; stackOrNote; stackThenAdd; stackThenBump; addOnly; showShelf; } }
