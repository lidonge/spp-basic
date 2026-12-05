domain opexv11;
application opexv11App { deploy opexv11; }
push group OrderBook services recordBuy, recordSell, reconcile, cancelOrder;
check pushdown strict;
schedule reconcile after recordBuy, recordSell;

quantumStore localValues {
    attribute MarketAccount.cash;
    attribute QueueItem.qty;
    attribute QueueItem.claim;
    attribute Position.balance;
}

primary {
    MarketAccount.symbol;
    QueueItem.orderId;
    Position.account;
}
