domain loop;
application loopApp { environment testing { deploy loop; transactions { mode: LOCAL; resource: loopResource; } } }
tables entities {
    table BOOK(Book) { primarykey(Book.code); snapshot(Book.lines); }
    table MARK(Mark) { primarykey(Mark.code); }
}
scope { local { markThenLink; saveLinked; savePointed; } }
web { expose markThenLink; expose saveLinked; expose savePointed; }
