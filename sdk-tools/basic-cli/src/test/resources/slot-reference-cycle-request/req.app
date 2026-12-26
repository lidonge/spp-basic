domain req;
application reqApp { environment testing { deploy req; transactions { mode: LOCAL; resource: reqResource; } } }
tables entities { table MARK(Mark) { primarykey(Mark.code); } }
requests {
    idempotency retention 3 days;
}
header requestContext {
    unique String globalSerialNumber;
    String callerId;
    String requestSerialNumber;
    String callMode;
    String callOrigin;
}
header responseContext {
    String status(Default = "OK");
}
scope {
    local(in requestContext, out responseContext) {
        duplicate key(Mark.code) facts(Mark.code) markThenLink;
    }
}
web { expose markThenLink; }
