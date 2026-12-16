domain wallet;

application walletApp {
    environment develop {
        deploy wallet;
        transactions { mode: LOCAL; resource: walletDatabase; }
    }
}

tables entities {
    table POSITIONS(Position) { primarykey(Position.uid, Position.currency); }
    table ESCROWS(Escrow) {
        primarykey(Escrow.seq);
        index escrowByFunding(Escrow.pay);
        foreignkey(Escrow.pay) references Position;
    }
}
scope { local { quantum resource(walletDatabase, Position.balance, Escrow.held) holdEscrow; } }
