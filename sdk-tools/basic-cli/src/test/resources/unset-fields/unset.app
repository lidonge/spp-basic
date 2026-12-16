domain unset;
application unsetDemo { environment develop { deploy unset; } }
scope { local { sumUp; } }
web { expose sumUp; }
