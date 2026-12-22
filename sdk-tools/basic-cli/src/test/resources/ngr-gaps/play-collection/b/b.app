domain b;
play Payer by a.Pocket { account = account; balance = balance; }
transactions { default at resource twoDb; }
tables entities { table NOTE(Note) { primarykey(Note.code); } }
scope { local { at resource(twoDb) persist note insert keys (code) insertNote; showPayer; writeNote; peekPayer; } }
