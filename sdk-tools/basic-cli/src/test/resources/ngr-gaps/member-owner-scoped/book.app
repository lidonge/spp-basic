domain book;
application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
scope { local { place; placeParked; release; unlink; park; hold; holdParked; unhold; closeHold; parkHold; inspect; seed; } }
