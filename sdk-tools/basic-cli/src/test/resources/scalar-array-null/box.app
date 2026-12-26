domain box;
application boxApp { environment testing { deploy box; transactions { mode: LOCAL; resource: boxResource; } } }
transactions { default at resource boxResource; }
tables contracts { table BOXES(Box) { primarykey(Box.code); } }
scope { local { at resource(boxResource) persist box insert keys (code) insertBox; touch; keep; readBox; } }
@parameter(path="echo", method="POST")
{ echo; }
web { expose echo; }
