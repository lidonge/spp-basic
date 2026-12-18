domain booking;
application bookingApp {
    environment develop {
        deploy booking;
        deploy balances;
        transactions { mode: LOCAL; resource: records; }
    }
}
play Source by balances.Purse { code = label; pocket = slot; cash = available; hold = reserved; }
transactions { default at resource records; }
scope { local { planHold; } }
