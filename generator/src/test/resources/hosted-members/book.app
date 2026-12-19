domain book;
application store { deploy book; }
push group Orders services place, release, closeItem;
schedule closeItem(Account, Queue, Input) after release;
group value Orders Account on Account.id;
primary { Item.code; }
tables entities {
    table ACCOUNT(Account) { primarykey(Account.id); }
    table QUEUE(Queue) { primarykey(Queue.id); }
}
quantumStore localValues { attribute Account.free; attribute Item.held; }
