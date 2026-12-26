domain grid;
application gridApp { environment testing { deploy grid; } }
scope { local { t1; } }
web { expose t1; }
