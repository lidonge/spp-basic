domain b;
play Payer by a.Pocket { account = account; tag = tag; tags = tags; kind = kind; blocks = blocks; }
transactions { default at resource twoDb; }
scope { local { showPayer; peekPayer; scrubPayer; } }
