domain nb;
application nbApp { environment testing { deploy nb; transactions { mode: LOCAL; resource: nbDb; } } }
transactions { default at resource nbDb; }
tables entities { table BOOK(Book) { primarykey(Book.account); } }
// The member table without a version column: write-back takes the row lock and checks the baseline image
// (Fable diff review condition 3, L-1223-member-writeback).
tables roles { table SPP_BLOCK(Block) { concurrency: snapshot; primarykey(Block.blockNo); } }
scope { local { at resource(nbDb) persist book insert keys (account) insertBook; addBlock; showBook; } }
