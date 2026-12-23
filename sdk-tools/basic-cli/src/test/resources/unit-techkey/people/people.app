domain people;
application keyShop { environment testing { deploy people; deploy shop; transactions { mode: LOCAL; resource: keyDb; } } }
transactions { default at resource keyDb; }
tables entities { table PEOPLE(Person) { primarykey(Person.customerNumber); } }
scope { local { findPerson; } }
