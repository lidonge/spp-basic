domain hold;
application holdApp { environment develop { deploy hold; transactions { mode: LOCAL; resource: holdDb; } } }
transactions { default at resource holdDb; }
scope { local { openHold; noteHold; inspect; seed; } }
