domain stockdesk;
application deskApp { environment testing { deploy stockdesk; transactions { mode: LOCAL; resource: deskDb; } } }
bind checkItemStamp to stockdesk.checkStamp;
bind checkItemName to stockdesk.checkName;
tables entities {
    table DESK_ITEMS(Item) { primarykey(Item.code); }
    table DESK_LOGS(ItemLog) { primarykey(ItemLog.code); }
}
scope { local {
    at resource(deskDb) persist item insert keys (code) insertItem;
    at resource(deskDb) persist itemLog insert keys (code) insertItemLog;
    checkStamp; checkName; checkItemStamp; checkItemName; reviseItem; maintainItem;
    at resource(deskDb) persist item update keys (code) updateItem;
    at resource(deskDb) persist item delete keys (code) deleteItem;
    at resource(deskDb) persist itemLog update keys (code) updateItemLog;
} }
