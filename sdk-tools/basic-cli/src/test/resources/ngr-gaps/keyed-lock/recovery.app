domain dormancy;
application dormancyApp { environment testing { deploy dormancy; transactions { mode: LOCAL; resource: dormancyDb; } } }
tables entities {
    table DORMANTS(Dormant) { primarykey(Dormant.accountNumber); }
    table SWEEP_SUMMARIES(SweepSummary) { primarykey(SweepSummary.code); }
}
scope { local {
    at resource(dormancyDb) persist dormant insert keys (accountNumber) insertDormant;
    at resource(dormancyDb) persist sweepSummary insert keys (code) insertSweepSummary;
    optional repository dormants where (accountNumber == dormants.accountNumber) using dormantRecords for update lockDormants;
    pickDormants; tallyDormants; sweepDormants;
    at resource(dormancyDb) persist sweepSummary update keys (code) updateSweepSummary;
} }
