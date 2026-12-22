domain book;
application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
scope { local { number(Hold.eventNo, "EV") place; openHold; cancelHold; expire; inspectBook; directRelease; seed; } }
