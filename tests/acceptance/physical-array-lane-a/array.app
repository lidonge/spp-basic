domain physicalarray;
tables entities { table PHYSICAL_ENTRIES(Entry) { primarykey(Entry.itemCode); index bySector(Entry.sector); } }
transactions { default at resource cashVoucherLaneA; }
application arrayExample {
    environment testing {
        deploy physicalarray;
        transactions { mode: LOCAL; resource: cashVoucherLaneA; }
    }
}
scope { local {
    at resource(cashVoucherLaneA) persist selection insert keys (itemCode) insertEntry;
    repository rows where (sector == selection.sector) using cashVoucherLaneARecords listEntries;
} }
