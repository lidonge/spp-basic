domain directory;
application directoryApp { environment testing { deploy directory; transactions { mode: LOCAL; resource: directoryResource; } } }
tables entities {
    table PEOPLE(Person) { primarykey(Person.code); unique index byContact(Person.email); }
}
tables roles {
    table MEMBERS(Member) { primarykey(Member.code); current(Member.email); }
}
tables contracts {
    table TICKETS(Ticket) {
        primarykey(Ticket.number);
        foreignkey(Ticket.owner) references Member;
        index byAssignee(Ticket.owner);
    }
}
transactions { default at resource directoryResource; }
scope { local {
    repository member where (email == search.email) using records byEmail;
    repository ticket where (owner.email == search.email) using records byOwner;
} }
