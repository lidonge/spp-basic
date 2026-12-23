domain bands;
application bandsDemo { environment testing { deploy bands; } }
scope { local { priceBands; } }
web { expose priceBands; }
