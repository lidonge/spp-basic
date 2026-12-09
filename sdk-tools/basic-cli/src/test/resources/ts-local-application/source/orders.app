domain orders;

application localTest {
    environment develop {
        deploy orders;
        deploy stock;
        transactions {
            mode: LOCAL;
            resource: records;
        }
    }
}

tables contracts {
    table ORDER_ENTRIES(Entry) {
        primarykey(Entry.referenceNumber);
    }
}

scope { local { placeEntry; readEntry; } }
web { expose placeEntry; expose readEntry; }
