domain counters;
application counterApp { environment develop { deploy counters; } }
scope { local { validate; countRows; count; } }
web { expose count; }
