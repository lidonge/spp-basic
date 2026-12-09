domain scoped;
application scopedApp {
    environment develop {
        deploy scoped;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
tables entities { table ITEMS(Item) { primarykey(Item.id); } }
web { expose guard; expose readItem; expose writeAndContinue; expose writeAndRollback; }
scope { local { guard; readItem; writeAndContinue; writeAndRollback; } }
