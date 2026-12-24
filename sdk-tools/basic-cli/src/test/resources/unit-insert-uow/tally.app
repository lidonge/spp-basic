domain tally;
application tallyApp {
    environment testing { deploy tally; transactions { mode: LOCAL; resource: tallyResource; } }
}
tables entities { table COUNTER(Counter) { primarykey(Counter.code); } }
transactions { default at resource tallyResource; }
