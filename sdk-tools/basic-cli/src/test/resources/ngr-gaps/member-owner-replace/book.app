domain book;
application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
scope { local { place; placeRenewed; release; unlink; hold; renewHold; holdAndRenew; inspect; seed; } }
