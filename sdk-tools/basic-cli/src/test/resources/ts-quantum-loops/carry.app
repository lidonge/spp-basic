domain carry;

application carryApp {
    environment develop {
        deploy carry;
        transactions { mode: LOCAL; resource: carryDatabase; }
    }
}

tables entities { table BANDS(Band) { primarykey(Band.bucket); } }
scope { local { moveAllowance; spendEnergy; } }
