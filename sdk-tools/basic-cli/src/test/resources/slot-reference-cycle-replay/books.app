domain books;
application booksApp { environment testing { deploy books; transactions { mode: LOCAL; resource: booksResource; } } }
tables contracts { table MARK(Mark) { primarykey(Mark.code); } }
requests { idempotency retention 1 day; duplicateWindow 30 seconds; }
header requestContext {
    unique String globalSerialNumber;
    String callerId;
    String requestSerialNumber;
    String callMode;
    String callOrigin;
}
header responseContext { String status(Default = "OK"); }
scope { local(in requestContext, out responseContext) {
    duplicate key(Mark.code) facts(Book.code) markLinked;
    duplicate key(Mark.code) facts(Book.code) markAfterLink;
} }
web { expose markLinked; expose markAfterLink; }
