domain ring;
application ringApp { environment testing { deploy ring; } }
scope { local { t11; } }
web { expose t11; }
