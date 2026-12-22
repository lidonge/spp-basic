domain b;
play Payer by a.Pocket { account = account; tag = tag; kind = kind; }
transactions { default at resource twoDb; }
scope { local { showPayer; scrubPayer; } }
