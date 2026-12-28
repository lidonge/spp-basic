domain kinds;
application kindsApp { environment testing { deploy kinds; transactions { mode: LOCAL; resource: kindsResource; } } }
tables contracts {
    table ITEMS(Item) {
        primarykey(Item.code);
    }
}
scope { local { bump; checkItem; readItem; addItem; increment; inspect; } }
@parameter(path="classify", method="POST")
@payload(request="item.kind=body.kind, item.loose=body.loose, item.count=body.count, item.lines=body.lines", response="count=item.count")
{ classify; }
@rejectionStatus(MALFORMED_REQUEST="409", fallback="410") { }
web { expose addItem; expose readItem; expose classify; expose plain; expose inspect; }
