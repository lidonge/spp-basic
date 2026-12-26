domain caps;
application capsApp { deploy caps; }
push group Spend services spend;
tables entities {
    table ACCOUNT(Account) { primarykey(Account.id); }
}
quantumStore localValues { attribute Account.free; attribute Account.used; attribute Account.lead; attribute Account.held; attribute Cap.left; }
