domain tally;
application tallyApp { environment testing { deploy tally; transactions { mode: LOCAL; resource: tallyResource; } } }
tables entities {
    table COUNTER(Counter) { primarykey(Counter.code); index byOpen(Counter.open, Counter.code); }
    table EVENT(Event) { primarykey(Event.id); }
    table SLOT(Slot) { primarykey(Slot.code, Slot.open); }
}
transactions { default at resource tallyResource; }
scope { local {
    persist counter update keys (code) compareVersion(counter.version) advanceVersion save;
    persist counters update keys (code) compareVersion(counters.version) advanceVersion saveAll;
    persist slot update keys (code, open) compareVersion(slot.version) advanceVersion saveSlot;
    optional repository slot where (code == slot.code and open == slot.open) readSlot;
    persist event update keys (id) compareVersion(event.version) advanceVersion saveEvent;
    optional repository counter where (code == counter.code) readCounter;
    optional repository event where (id == event.id) readEvent;
    optional repository events where (id == events.id) readEntries;
    optional repository counters where (code == counters.code) for update lockCounters;
    repository counter where (open == OPEN and code == tick.code) findOpen;
    repository counter where (open == tick.open and code == tick.code) findFlagged;
    repository counter where (open == OPEN and code == tick.code) for update findOpenLocked;
} }
