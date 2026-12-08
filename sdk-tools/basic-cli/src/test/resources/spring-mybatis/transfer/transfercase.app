domain transfercase;
application transferApp {
    environment develop {
        deploy transfercase;
        transactions {
            mode: LOCAL;
            resource: localDatabase;
        }
    }
}
tables entities {
    table SOURCE_ACCOUNTS(DebitAccount) {
        primarykey(DebitAccount.accountId);
    }
    table DESTINATION_ACCOUNTS(CreditAccount) {
        primarykey(CreditAccount.accountId);
    }
}
scope {
    local {
        calculateAmount;
        moveBalance;
        previewPayment;
        submitPayment;
    }
}
web {
    expose previewPayment;
    expose submitPayment;
}
