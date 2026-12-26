domain b;
play Payer by a.Pocket { account = account; tag = tag; }
transactions { default at resource twoDb; }
scope { local { showPayer; knotPayer; } }
