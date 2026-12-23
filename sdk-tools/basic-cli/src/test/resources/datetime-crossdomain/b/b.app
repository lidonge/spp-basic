domain b;
play Payer by a.Pocket { account = account; opened = opened; }
transactions { default at resource twoDb; }
scope { local { showPayer; } }
web { expose showPayer; }
