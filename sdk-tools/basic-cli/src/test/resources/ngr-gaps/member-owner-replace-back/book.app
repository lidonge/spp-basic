domain book;
application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
scope { local { place; placeRenewed; placeParked; release; releaseRenewed; releaseParked; unlink; unlinkParked; hold; holdParked; renewAndClose; closeBothAndRenew; inspect; seed; } }
