domain gaps;
application gapsDemo { environment develop { deploy gaps; } }
scope { local { runSamples; } }
web { expose runSamples; }
