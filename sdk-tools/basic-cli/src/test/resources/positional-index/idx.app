domain idx;
application idxApp { environment develop { deploy idx; } }
scope { local { choose; run; } }
