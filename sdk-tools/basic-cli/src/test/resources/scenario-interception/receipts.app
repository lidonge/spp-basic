domain receipts;
application receiptApp {
    environment develop { deploy receipts; transactions { mode: LOCAL; resource: localDatabase; } }
}
tables entities { table ITEMS(Item) { primarykey(Item.code); } }
transactions { default at resource localDatabase; }
scope { local { receive; persist item insert keys (code) insertItem; } }
web { expose receive; }
technical services { receipt; }
intercept receive { before: receipt; after: receipt; failure: receipt; }
