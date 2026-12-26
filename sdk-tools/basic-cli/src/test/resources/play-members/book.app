domain book;
application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
tables entities { table SHELF(Shelf) { primarykey(Shelf.code); } }
play Giver by book.Shelf { code = code; }
scope { local { openShelf; place; lookup; } }
