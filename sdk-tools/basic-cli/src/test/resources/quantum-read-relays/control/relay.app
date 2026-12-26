domain relay;
application relayApp { environment testing { deploy relay; transactions { mode: LOCAL; resource: relayDb; } } }
transactions { default at resource relayDb; }
scope { local { number(Hold.eventNo, "EV") place; openHold; seed; } }
