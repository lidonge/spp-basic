domain ledger;

tables entities {
    table TARIFFS(Tariff) { primarykey(Tariff.tier, Tariff.region); }
    table SURCHARGES(Surcharge) { primarykey(Surcharge.tier); }
}

blank Tariff.tier { read: null, "", spaces; write: ""; }
blank Surcharge.tier { read: null, "", spaces; write: ""; }
