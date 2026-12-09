domain dates;
application dateDemo {
    environment develop {
        deploy dates;
        transactions { mode: LOCAL; resource: demoDatabase; }
    }
}
tables contracts {
    table TERMS(Term) {
        primarykey(Term.termCode);
    }
}
scope { local { calculateTerm; readTerm; } }
web { expose calculateTerm; expose readTerm; }
