domain hold;
application holdApp {
    environment develop {
        deploy hold;
    }
}
tables entities { table ACCOUNTS(Account) { primarykey(Account.code); } }
tables contracts { table TICKETS(Ticket) { primarykey(Ticket.code); } }
scope { local {
    saga resource(stock) updateAccount;
    saga resource(tickets) persist ticket insert keys (code) addTicket;
    seed; openTicket; openHold; holdThenFail; noteThenFail; inspect;
} }
