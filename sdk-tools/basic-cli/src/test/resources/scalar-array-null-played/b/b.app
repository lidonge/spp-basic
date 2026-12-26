domain b;
play Payer by a.Pocket { account = account; tag = tag; tags = tags; kind = kind; blocks = blocks; kinds = kinds; labels = labels; }
transactions { default at resource twoDb; }
scope { local { showPayer; peekPayer; scrubPayer; } }
