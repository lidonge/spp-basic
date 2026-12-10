domain gaph;

application gapapp {
    environment testing {
        deploy gapa;
        deploy gapb;
        deploy gaph;
        transactions {
            mode: LOCAL;
            resource: gapDb;
        }
    }
}

header requestContext {
    unique String globalSerialNumber;
}

header responseContext {
    String status(Default = "OK");
}

tables entities {
    table GAP_HOLDER(Holder) {
        primarykey(Holder.id);
    }
}

scope {
    local(in requestContext, out responseContext) {
    }
}

play Peer by gaph.Holder { id = id; balance = balance; }
