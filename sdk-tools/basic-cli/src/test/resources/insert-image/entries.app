domain entries;
application entriesApp {
    environment testing { deploy entries; transactions { mode: LOCAL; resource: entryDb; } }
}
tables entities { table ENTRIES(Entry) { primarykey(Entry.id, Entry.step); } }
scope { local { storeAndRead; storeAndUpdate; } }
