domain b;
play Payer by a.Pocket { account = account; opened = opened; zero = zero; past = past; missing = missing; }
transactions { default at resource twoDb; }
scope { local { showPayer; } }
web { expose showPayer; }
