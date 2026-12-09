domain inventory;
application inventoryApp {
    environment develop {
        deploy inventory;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
tables contracts {
    table ENTRIES(Entry) {
        primarykey(Entry.groupCode, Entry.itemCode, Entry.sequence);
        index byDetail(Entry.detail);
    }
}
scope { local { addEntry; lookupDetail; lookupBlank; lookupNumber; findEntry; insertEntry; } }
web { expose addEntry; expose lookupDetail; expose lookupBlank; expose lookupNumber; }
