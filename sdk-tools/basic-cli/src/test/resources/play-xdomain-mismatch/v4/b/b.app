domain b;
play Payer by a.Pocket { account = account; kind = kind; }
transactions { default at resource twoDb; }
scope { local { showPayer; } }
