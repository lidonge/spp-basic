domain matrix;
application matrixApp {
    environment testing {
        deploy matrix;
        transactions { mode: LOCAL; resource: matrixResource; }
    }
}
transactions { default at resource matrixResource; }
tables roles { table MATRIX_RECORDS(Record) { primarykey(Record.code); concurrency: snapshot; } }
tables entities { table MATRIX_ACCOUNTS(Account) { primarykey(Account.code); } }
tables contracts {
    table MATRIX_INPUTS(Input) { primarykey(Input.code); }
    table MATRIX_ARCHIVES(Archive) { primarykey(Archive.code); }
}
scope { local {
    keepInput; keepRecord; reviseRecord; readRecord;
    openAccount; readAccount;
    repository account where (code == account.code) using records findAccount;
    keepArchive; readArchive;
} }
play Origin by matrix.Account { code = code; cash = cash; }
play Destination by matrix.Account { code = code; cash = cash; }
web { expose keepArchive; expose readArchive; }
