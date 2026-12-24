domain book;
application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
scope { local { place; moveAndFund; fundParked; hold; park; topUp; inspect; seed; } }
