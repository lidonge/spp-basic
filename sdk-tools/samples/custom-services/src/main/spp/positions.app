domain positions;

tables entities {
    table POSITIONS(Position) {
        primarykey(Position.account, Position.currency);
    }
}

tables entities {
    table ADMISSIONS(Admission) { primarykey(Admission.account); }
}

scope { local { fundHolds; fundExistingHolds; } }

blank ADMISSIONS.returnCode { read: null, "", spaces; write: spaces; }
blank ADMISSIONS.account { read: spaces; write: spaces; }

tables entities {
    table HOLDS(Hold) {
        concurrency: snapshot;   // tests inspect the snapshot representation
        primarykey(Hold.code);
        foreignkey(Hold.receive) references Position;
    }
}

scope {
    local {
        distribute;
        distributeHolds;
        prepareFundedHold;
        fundNewHold;
        persist holds insert keys (code) number(holds.code, "HOLD") insertFundedHolds;
    }
}
