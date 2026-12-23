domain rekey;
application rekeyApp { environment testing { deploy rekey; } }
scope { local { reorder; } }
web { expose reorder; }
bind Board.entries implementation "spp.lib.LinkedOrderedQueue" { };
