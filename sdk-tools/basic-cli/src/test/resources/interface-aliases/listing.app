domain listing;
application listingApp { environment testing { deploy listing; transactions { mode: LOCAL; resource: listingResource; } } }
tables contracts {
    table ENTRIES(Entry) {
        primarykey(Entry.itemCode);
        index byGroup(Entry.groupCode, Entry.itemCode, Entry.sequence);
    }
}
scope { local {
    touch; preview; readRange; addEntry;
    repository rows where (groupCode == start.groupCode and
        (itemCode, sequence) >= (start.itemCode, start.sequence)) first 5 descending scan;
} }
// A projected route on a scenario whose participants include a collection (A-571 G8).
@parameter(path="ranges/{group}", method="GET")
@payload(request="Cursor.groupCode=path.group, Cursor.itemCode=query.from, Cursor.sequence=query.at")
{ readRange; }
// Two interface blocks on one scenario: two routes, each with its own projection and tag (A-571 G1).
@parameter(path="entries/{id}", method="POST")
@payload(request="item.groupCode=path.id, item.itemCode=query.code, item.detail=body.entry.details, item.sequence=body.entry.order",
         response="record.code=item.itemCode, record.details=item.detail, reference=item.groupCode, sequence=item.sequence")
{ preview; }
@parameter(path="Groups/{groupId}/Entries/{entryId}/Preview", method="PUT", tag="Groups")
@payload(request="item.groupCode=path.groupId, item.itemCode=path.entryId, item.sequence=body.Order",
         response="Group.Reference=item.groupCode, Group.Entry=item.itemCode, NextOrder=item.sequence")
{ preview; }
web { expose readRange; expose preview; }
