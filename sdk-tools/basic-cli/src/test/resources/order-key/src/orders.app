domain orders;
application warehouse { environment develop { deploy orders; transactions { mode: LOCAL; resource: localDatabase; } } }
tables entities { table ITEMS(Item) { primarykey(Item.code); } }
transactions { default at resource localDatabase; }
@idempotencyResult(onDuplicate="ALREADY_RECEIVED") { receive; }
scope { local {
    idempotency key(delivery.reference) facts(delivery.units) window 3 days receive;
} }
web { expose open; expose receive; }
