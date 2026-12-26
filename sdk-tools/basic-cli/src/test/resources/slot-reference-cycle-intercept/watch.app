domain watch;
application watchApp { environment testing { deploy watch; transactions { mode: LOCAL; resource: watchResource; } } }
tables entities { table MARK(Mark) { primarykey(Mark.code); } }
scope { local { watched; pointed; } }
web { expose watched; expose pointed; }
technical services { observer; }
intercept link { after: observer; }
intercept point { after: observer; }
