domain gapb;

header requestContext {
    unique String globalSerialNumber;
}

header responseContext {
    String status(Default = "OK");
}

tables entities {
    table GAP_NOTE(Note) {
        primarykey(Note.id);
    }
}

scope {
    local(in requestContext, out responseContext) {
    }
}
