domain racks;
application racksApp {
    environment develop {
        deploy racks;
        transactions { mode: LOCAL; resource: localDatabase; }
    }
}
transactions { default at resource localDatabase; }
tables entities { table SHELVES(Shelf) { primarykey(Shelf.code); } }
tables roles { table SPP_BLOCK(Block) { primarykey(Block.blockNo); } }
scope { local { openShelf; addBlock; chainRead; lastRead; typesRead; typesLastRead; arithRead; compareRead; checkRead; plainRead; maxRead; minAllRead; maxAllRead; oneNoneRead; oneExactRead; oneManyRead; atRead; guardedRead; optsRead; optsLastRead; priceToOpt; bonusArith; bonusCompare; bonusCompound; decimalRead; copyStoredRead; storedNullRead; localView; bonusView; nestedView; countView; positionView; showShelf; } }
