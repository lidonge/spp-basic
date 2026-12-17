domain pools;
tables entities { table POOL_ENTRIES(PoolEntry) { primarykey(PoolEntry.code); } }
scope { local {
    checkOpen; openPool;
    optional repository entry where (code == entry.code) readPoolEntry;
    optional repository entry where (code == entry.code) for update holdPoolEntry;
    at resource(seatDb) persist poolEntry insert keys (code) insertPoolEntry;
} }
