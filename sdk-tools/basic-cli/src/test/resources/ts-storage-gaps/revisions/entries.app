domain entries;
application entryApp {
    environment develop {
        deploy entries;
        transactions { mode: LOCAL; resource: records; }
    }
}
tables entities { table ENTRY(Entry) { primarykey(Entry.code); } }
transactions { default at resource records; }
scope { local {
    optional repository entry where (code == entry.code) using storage readEntry;
    persist entry insertIfAbsent keys (code) ensureEntry;
    persist entry insert keys (code) number(entry.code, "EN") issueEntry;
    persist entry update keys (code) compareVersion(entry.version) advanceVersion saveEntry;
} }
