domain petshop;

technical services {
    invocationTrace;
}

intercept scenarios {
    before: invocationTrace;
    after: invocationTrace;
    failure: invocationTrace;
}

intercept findBuyer, rejectPetReservation, insertPetReservationAgreement {
    before: invocationTrace;
    after: invocationTrace;
    failure: invocationTrace;
}
