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
    }
}
scope { local {
    at resource(localDatabase) persist result insert keys (groupCode, itemCode, sequence) saveView;
    at resource(localDatabase) persist result update keys (groupCode, itemCode, sequence) reviseView;
    at resource(localDatabase) persist result delete keys (groupCode, itemCode, sequence) deleteView;
    repository rows where (groupCode == start.groupCode and
        (itemCode, sequence) >= (start.itemCode, start.sequence)) first 5 descending scan;
    repository rows where (groupCode in criteria.codes) choose;
} }
web { expose addProjected; expose updateProjected; expose deleteProjected; expose readRange; expose readCodes; }
