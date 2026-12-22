domain pair;
application pairApp { environment testing { deploy pair; } }
scope { local { both; one; } }
web { expose both; expose one; }
