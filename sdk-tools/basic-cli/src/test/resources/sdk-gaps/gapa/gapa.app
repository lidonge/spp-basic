domain gapa;

header requestContext {
    unique String globalSerialNumber;
}

header responseContext {
    String status(Default = "OK");
}

tables entities {
    table GAP_ACCT(Acct) {
        primarykey(Acct.id);
    }
}

scope {
    local(in requestContext, out responseContext) {
    }
}
