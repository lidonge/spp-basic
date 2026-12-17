domain opexv11;
nullable OrderRequest.quantity, OrderRequest.price, OrderRequest.budget;
decimal default (32,14) as long128;
decimal (18,10) as long;
application opexv11App { deploy opexv11; }
push group OrderBook services recordBuy, recordSell, matchBooks, settleBooks, closeOrders, cancelOrder;
check pushdown strict;
bind BookQueue.items : ring;
bind MarketAccount.bids : ring;
bind MarketAccount.asks : ring;
bind MarketAccount.fresh : ring;
group value OrderBook Market on MarketAccount.symbol;
schedule matchBooks(config, market, report) after recordBuy, recordSell;
schedule settleBooks(market, report) after matchBooks;
schedule closeOrders(market) after settleBooks;

quantumStore localValues {
    attribute MarketAccount.cash;
    attribute QueueItem.qty;
    attribute QueueItem.claim;
    attribute QueueItem.improvement;
    attribute Position.balance;
}

primary {
    MarketAccount.symbol;
    QueueItem.orderId;
    Position.account;
}
