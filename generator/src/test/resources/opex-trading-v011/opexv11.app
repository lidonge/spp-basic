domain opexv11;
application opexv11App { deploy opexv11; }
push group OrderBook services recordBuy, recordSell, reconcile, cancelOrder;
check pushdown strict;
bind BookQueue.items : ring;
bind MarketAccount.bids : ring;
bind MarketAccount.asks : ring;
bind MarketAccount.fresh : ring;
group value OrderBook Market on MarketAccount.symbol;
schedule reconcile(config, market, report) after recordBuy, recordSell;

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
