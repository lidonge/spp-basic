domain stamps;
application stampsApp { environment testing { deploy stamps; transactions { mode: LOCAL; resource: stampsResource; } } }
tables contracts {
    table CARDS(Card) {
        primarykey(Card.code);
    }
}
scope { local { keep; step; show; } }
web { expose keep; expose step; expose show; }
