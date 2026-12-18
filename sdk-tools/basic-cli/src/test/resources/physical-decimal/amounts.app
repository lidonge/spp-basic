domain amounts;
application amountsApp { environment testing { deploy amounts; } }
scope { local { calculateAmounts; measure; } }
web { expose measure; }
