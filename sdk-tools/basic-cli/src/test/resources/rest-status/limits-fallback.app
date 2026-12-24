domain limits;
application limitsApp { environment testing { deploy limits; transactions { mode: LOCAL; resource: limitsResource; } } }
tables contracts {
    table ROWS(Row) {
        primarykey(Row.code);
    }
}
scope { local { open; place; } }
@parameter(path="place", method="POST")
@payload(request="row.code=body.code, row.mode=body.mode, row.divisor=body.divisor", response="code=row.code, amount=row.amount")
{ place; }
@rejectionStatus(ACCOUNT_FROZEN="403", HOLD_PLACED="503", fallback="410") { }
web { expose open; expose place; }
