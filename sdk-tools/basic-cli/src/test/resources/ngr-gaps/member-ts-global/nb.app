domain nb;
application nbApp { environment testing { deploy nb; transactions { mode: LOCAL; resource: nbDb; } } }
transactions { default at resource nbDb; }
tables entities { table BOOK(Book) { primarykey(Book.account); } table BIN(Bin) { primarykey(Bin.code); } }
tables roles { table BLOCK(Block) { primarykey(Block.blockNo); } }
scope { local { at resource(nbDb) persist book insert keys (account) insertBook; persist book update keys (account) compareVersion(book.version) advanceVersion saveBook; persist bin insert keys (code) insertBin; persist bin update keys (code) compareVersion(bin.version) advanceVersion saveBin; makeBook; attach; attachBin; bump; seed; seedBin; attachBump; createAttach; createWith; createBump; showBook; showBin; } }
