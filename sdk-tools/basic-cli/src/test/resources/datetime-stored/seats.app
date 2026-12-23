domain seats;
application seatsApp { environment testing { deploy seats; transactions { mode: LOCAL; resource: seatsResource; } } }
requests { idempotency retention 1 day; duplicateWindow 30 seconds; }
header requestContext {
    unique String globalSerialNumber;
    String callerId;
    String requestSerialNumber;
    String callMode;
    String callOrigin;
}
header responseContext { String status(Default = "OK"); }
tables entities { table PERSONS(Person) { primarykey(Person.pid); } }
tables roles { table SEATS(Seat) { primarykey(Seat.person.pid); performers inline; } }
tables contracts { table STAMPS(Stamp) { primarykey(Stamp.code); } }
scope { local(in requestContext, out responseContext) {
    storePerson; storeSeat; readSeat;
    duplicate key(Stamp.code) facts(Stamp.at) mark;
} }
web { expose storeSeat; expose mark; }
