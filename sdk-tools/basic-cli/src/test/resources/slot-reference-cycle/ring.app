domain ring;
application ringApp { environment testing { deploy ring; } }
scope { local { t11a; t11b; t11c; t11d; t11e; t11f; t13a; t13b; t13c; t13d; } }
web { expose t11a; expose t11b; expose t11c; expose t11d; expose t11e; expose t11f; expose t13a; expose t13b; expose t13c; expose t13d; }
