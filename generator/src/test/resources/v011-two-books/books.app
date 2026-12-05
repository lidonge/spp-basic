domain books;
application booksApp { deploy books; }
quantumStore localValues {
    attribute MarketAccount.cash;
    attribute QueueItem.qty;
    attribute QueueItem.claim;
    attribute PayPosition.balance;
    attribute ReceivePosition.balance;
    attribute FeeBaseAccount.balance;
    attribute FeeQuoteAccount.balance;
}
primary {
    MarketAccount.symbol;
    QueueItem.orderId;
    PayPosition.account;
    ReceivePosition.account;
    FeeBaseAccount.account;
    FeeQuoteAccount.account;
}
