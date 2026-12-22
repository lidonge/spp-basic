domain share;
application shareApp { environment testing { deploy share; } }
scope { local { run; keep; } }
web { expose run; expose keep; }
