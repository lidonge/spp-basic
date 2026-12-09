domain stock;

tables contracts {
    table STOCK_ENTRIES(Entry) {
        primarykey(Entry.referenceNumber);
    }
}

scope { local { recordEntry; } }
web { expose recordEntry; }
