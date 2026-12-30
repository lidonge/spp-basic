domain shelf;
application shelfApp { environment testing { deploy shelf; transactions { mode: LOCAL; resource: shelfResource; } } }
tables entities {
    table PLAN(Plan) { readCache: caffeine; primarykey(Plan.code); }
    table BIN(Bin) { readCache: caffeine; primarykey(Bin.code); }
    table PARCEL(Parcel) { readCache: caffeine; primarykey(Parcel.code); }
    table SLIP(Slip) { readCache: invocation; primarykey(Slip.code); }
}
transactions { default at resource shelfResource; }
scope { local {
    optional repository plan where (code == plan.code) readPlan;
    optional repository bin where (code == bin.code) readBin;
} }
