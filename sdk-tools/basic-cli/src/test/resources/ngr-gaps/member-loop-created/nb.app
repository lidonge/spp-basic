domain nb;
application nbApp { environment testing { deploy nb; transactions { mode: LOCAL; resource: nbDb; } } }
transactions { default at resource nbDb; }
tables entities { table BOOK(Book) { primarykey(Book.account); } }
scope { local { at resource(nbDb) persist book insert keys (account) insertBook; persist book update keys (account) compareVersion(book.version) advanceVersion saveBook; makeBook; attachAndBump; attach; bump; oneCalc; twoCalcs; noUpdate; createWith; createBump; showBook; } }
