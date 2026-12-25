domain book;
application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
scope { local { place; placeRenewed; release; fund; dropAndFund; swapBack; hold; swapBackAndFund; dropFundAndRenew; inspect; seed; } }
