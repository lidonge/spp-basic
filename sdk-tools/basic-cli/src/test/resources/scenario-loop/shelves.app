domain shelves;
application shelvesApp {
    environment develop {
        deploy shelves;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table ACCOUNTS(Account) { primarykey(Account.code); } }
scope { local { review; apply; applyThree; survey; sweep; openAccount; countIf; countGuarded; countInTransaction; countOnFailure; countPositive; applyOrNote; } }
