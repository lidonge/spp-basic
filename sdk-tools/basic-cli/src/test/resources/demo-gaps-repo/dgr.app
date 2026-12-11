domain dgr;
application dgrApp { environment testing { deploy dgr; transactions { mode: LOCAL; resource: dgrDb; } } }
tables entities {
    table ENTRIES(Entry) {
        primarykey(Entry.code);
        index byGroup(Entry.groupCode, Entry.sequence);
    }
}
scope { local {
    repository rows where (groupCode == HOME) homeRows;
    repository rows where (groupCode == HOME and sequence >= FIRST) homeFrom;
    listHome; listHomeFrom; addEntry;
} }
