domain calc;
application localCalc { deploy calc; }
transactions { default at resource pool; }
pushdown measure to pool;
tables entities {
    table CELLS(Cell) { primarykey(Cell.cellCode); index byLevel(Cell.level); }
}
quantumStore balances { attribute Cell.balance; }
scope { local {
    repository cells where (level >= operands.left) first 256 using pool for update readPool;
    persist cells update keys (cellCode) savePool;
} }
phy {
    quantumStore balances {
        adapter jdbcQuantum;
        config journalTable = "calc_journal";
        config valueTable = "calc_value";
        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
        config datasourceUrl = "jdbc:h2:mem:calcs";
        config driverClassName = "org.h2.Driver";
    }
    repository pool {
    adapter jdbcObjectRepository;
    config default = true;
    config persistenceMode = LOCAL;
    config persistenceResource = pool;
    config appDdlTables = true;
    config datasourceUrl = "jdbc:h2:mem:calcs";
    config driverClassName = "org.h2.Driver";
} }
