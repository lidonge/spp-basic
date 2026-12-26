domain kinds;
application kindsApp { environment testing { deploy kinds; transactions { mode: LOCAL; resource: kindsResource; } } }
tables contracts {
    table ITEMS(Item) {
        primarykey(Item.code);
    }
}
scope { local { bump; addItem; increment; inspect; } }
@parameter(path="classify", method="POST")
@payload(request="item.kind=body.kind, item.loose=body.loose, item.count=body.count, item.lines=body.lines", response="count=item.count")
{ classify; }
web { expose classify; expose plain; expose inspect; }
