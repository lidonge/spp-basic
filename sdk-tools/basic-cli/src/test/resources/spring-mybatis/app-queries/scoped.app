domain scoped;
tables entities { table ITEMS(Item) { primarykey(Item.id); index byLabel(Item.label); } }
scope { local {
    repository items where (label == item.label) using records listMatchingItems;
    query items using mybatis "mappers/items.xml#matching" readWithSql;
    byRepository;
    bySql;
} }
web { expose byRepository; expose bySql; }
