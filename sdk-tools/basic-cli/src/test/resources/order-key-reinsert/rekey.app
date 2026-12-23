domain rekey;
application rekeyApp { environment testing { deploy rekey; } }
scope { local { reorder; } }
web { expose reorder; }
