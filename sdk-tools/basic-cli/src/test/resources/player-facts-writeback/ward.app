domain ward;
application wardApp { environment testing { deploy ward; transactions { mode: LOCAL; resource: fxDb; } } }
tables entities { table BOX(Box) { primarykey(Box.code); snapshot(Box.note); } }
transactions { default at resource fxDb; }
play Tab by ward.Box { code = code; tag = tag; note = note; items = items; }
scope { local { plant; mark; peek; } }
