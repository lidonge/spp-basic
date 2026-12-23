domain instants;
application instantsApp { environment testing { deploy instants; transactions { mode: LOCAL; resource: instantsResource; } } }
tables contracts {
    table STAMPS(Stamp) {
        primarykey(Stamp.code);
    }
}
scope { local { moveStamp; spanStamp; compareStamp; withinStamp; convertStamp; parseStamp; keepStamp; readStamp; } }
web { expose moveStamp; expose spanStamp; expose compareStamp; expose withinStamp; expose convertStamp; expose parseStamp; expose keepStamp; expose readStamp; }
