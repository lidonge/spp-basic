domain pools;
tables entities { table POOL_ENTRIES(PoolEntry) { primarykey(PoolEntry.code); } }
scope { local {
    checkOpen; openPool;
    optional repository entry where (code == entry.code) readPoolEntry;
    at resource(seatDb) persist poolEntry insert keys (code) insertPoolEntry;
} }
