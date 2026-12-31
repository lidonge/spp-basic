domain caps;
application capsApp { deploy caps; }
push group Moves services accrue, reduce, count, keep, plain, shape;
tables entities {
    table ACCOUNT(Account) { primarykey(Account.id); }
}
quantumStore localValues { attribute Account.free; attribute Account.used; }
