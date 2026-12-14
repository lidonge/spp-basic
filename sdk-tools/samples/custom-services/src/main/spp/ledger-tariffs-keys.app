domain ledger;

tables entities {
    table QUOTES(Quote) { primarykey(Quote.quoteType, Quote.currency); }
    table FEES(Fee) { primarykey(Fee.tier); readCache: invocation; }
    table LEVIES(Levy) { primarykey(Levy.tier, Levy.region); }
    table TICKETS(Ticket) { primarykey(Ticket.code); index(Ticket.channel); }
}
blank Ticket.channel { read: null, "", spaces; write: ""; key; }

// A key part declared blankable is a valid key value for reads and writes.
blank Quote.quoteType { read: null, "", spaces; write: ""; key; }
blank Fee.tier { read: null, "", spaces; write: ""; key; }
// Levy.tier is not declared: a blank part stays a missing key.
blank Levy.tier { read: null, "", spaces; write: ""; }
