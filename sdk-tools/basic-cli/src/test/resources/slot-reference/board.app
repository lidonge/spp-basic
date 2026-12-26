domain pf;
application pfApp { environment testing { deploy pf; } }
scope { local { t1; t3; t2; t4a; t4b; t4c; t5; t5b; t6a; t6b; tk; } }
web { expose t1; expose t3; expose t2; expose t4a; expose t4b; expose t4c; expose t5; expose t5b; expose t6a; expose t6b; expose tk; }
