domain stock;
tables entities { table BIN(Bin) { primarykey(Bin.code); } table SLOT(Slot) { primarykey(Slot.code); } }
transactions { default at resource bookDb; }
scope { local { seed; } }
