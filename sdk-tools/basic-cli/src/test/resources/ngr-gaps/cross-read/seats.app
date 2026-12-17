domain seats;
application seatApp { environment testing { deploy seats; deploy pools; transactions { mode: LOCAL; resource: seatDb; } } }
bind checkOpen to pools.checkOpen;
bind addPoolEntry to pools.insertPoolEntry;
bind readPoolEntry to pools.readPoolEntry;
bind lockPoolEntry to pools.holdPoolEntry;
tables entities { table SEAT_REPORTS(SeatReport) { primarykey(SeatReport.code); } }
scope { local {
    checkOpen; addPoolEntry; readPoolEntry; lockPoolEntry; forgetSize; noteSize; recordEntry;
    at resource(seatDb) persist seatReport insert keys (code) insertSeatReport;
    at resource(seatDb) persist seatReport update keys (code) updateSeatReport;
} }
