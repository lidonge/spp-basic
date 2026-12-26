domain gaps;
application gapsApp { environment testing { deploy gaps; transactions { mode: LOCAL; resource: gapsResource; } } }
tables contracts {
    table ROWS(Row) {
        primarykey(Row.code);
    }
}
scope { local { open; place; quiet; peek; stamp; dayBody; dayPath; dayQuery; } }
@parameter(path="place", method="POST")
@payload(request="row.code=body.code, row.day=body.day", response="code=row.code, level=row.level")
{ place; }
@parameter(path="quiet", method="POST")
@payload(request="row.code=body.code", response="code=row.code, rank=row.owner.rank")
{ quiet; }
@parameter(path="peek", method="POST")
@payload(request="row.code=body.code", response="code=row.code, level=row.level")
{ peek; }
@parameter(path="day-body", method="POST")
@payload(request="row.code=body.code, row.day=body.day", response="code=row.code, day=row.day")
{ dayBody; }
@parameter(path="day-path/{day}", method="POST")
@payload(request="row.code=body.code, row.day=path.day", response="code=row.code, day=row.day")
{ dayPath; }
@parameter(path="day-query", method="POST")
@payload(request="row.code=body.code, row.day=query.day", response="code=row.code, day=row.day")
{ dayQuery; }
web { expose open; expose place; expose quiet; expose peek; expose stamp; expose dayBody; expose dayPath; expose dayQuery; }
