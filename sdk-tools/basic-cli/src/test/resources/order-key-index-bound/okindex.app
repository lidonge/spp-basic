domain okindex;
application okindexApp { environment testing { deploy okindex; } }
scope { local { rekey; crossRekey; } }
web { expose rekey; expose crossRekey; }
bind Board.entries implementation "spp.lib.LinkedOrderedQueue" { };
bind Shelf.entries implementation "spp.lib.LinkedOrderedQueue" { };
