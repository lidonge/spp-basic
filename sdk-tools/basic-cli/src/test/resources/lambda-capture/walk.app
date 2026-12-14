domain walk;
application walkApp { environment develop { deploy walk; } environment testing { deploy walk; } }
scope { local { walk; walkOrder; } }
