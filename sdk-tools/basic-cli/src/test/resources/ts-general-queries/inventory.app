domain inventory;
tables contracts {
    table ENTRIES(Entry) {
        primarykey(Entry.itemCode);
        index byGroup(Entry.groupCode, Entry.itemCode, Entry.sequence);
    }
}
scope { local {
    repository rows where (groupCode == start.groupCode and
        (itemCode, sequence) >= (start.itemCode, start.sequence)) first 5 descending scan;
    repository rows where (groupCode in criteria.codes) choose;
} }
@parameter(path="entries/{id}", method="POST")
@payload(request="item.groupCode=path.id, item.itemCode=query.code, item.detail=body.entry.details, item.sequence=body.entry.order",
         response="record.code=item.itemCode, record.details=item.detail, reference=item.groupCode, sequence=item.sequence")
{ preview; }
web { expose readRange; expose readCodes; expose preview; }
