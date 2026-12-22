domain b;
play Payer by a.Pocket { account = account; tag = tag; tags = tags; }
transactions { default at resource twoDb; }
scope { local { showPayer; } }
