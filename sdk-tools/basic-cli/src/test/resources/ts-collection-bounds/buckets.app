domain buckets;

application booking {
    environment develop {
        deploy buckets;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}

tables entities { table BUCKETS(Bucket) { primarykey(Bucket.id); } }
scope { local { book; reserveUnits; } }
