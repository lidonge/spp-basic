domain scoped;
tables entities { table ITEMS(Item) { primarykey(Item.id); } }
scope { local {
    repository(argument(0, Item.label), items) using records listMatchingItems;
    query items using mybatis "mappers/items.xml#matching" readWithSql;
    byRepository;
    bySql;
} }
web { expose byRepository; expose bySql; }
