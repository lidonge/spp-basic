domain shelves;
application shelvesApp {
    environment develop {
        deploy shelves;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
@rejectionStatus(SCENARIO_LOOP_BOUND_EXCEEDED="422") { }
@parameter(path="positive", method="POST")
@payload(request="Batch.lines=body.lines", response="batch.visited=Batch.visited, batch.total=Batch.total")
{ countPositive; }
web { expose countPositive; }
tables entities { table ACCOUNTS(Account) { primarykey(Account.code); } }
scope { local { review; apply; applyThree; survey; sweep; openAccount; countIf; countGuarded; countInTransaction; countOnFailure; countPositive; applyOrNote; } }
