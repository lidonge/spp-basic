domain receipts;
application receiptApp {
    environment develop {
        deploy receipts;
        transactions { mode: LOCAL; resource: records; }
    }
}
tables entities { table RECEIPT(Receipt) { primarykey(Receipt.code); } }
transactions { default at resource records; }
scope { local {
    query tally using mybatis "mappers/receipts.xml#count" countReceipts;
    repository receipt where (code == receipt.code) using storage findReceipt;
    persist receipt insert keys (code) number(receipt.code, "RC") createReceipt;
    persist receipts upsert keys (code) saveRows;
    persist receipts insertIfAbsent keys (code) ensureRows;
    persist receipts delete keys (code) deleteRows;
} }
