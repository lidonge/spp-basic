domain book;
application bookApp { environment testing { deploy stock; deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
transactions { default at resource bookDb; }
play Source by stock.Bin { code = code; free = free; }
scope { local { number(Item.id, "I") addItem; put; pop; inspect; } }
