package com.servpp.calc;

/** A failed require aborts evaluation with its declared business code. */
public final class CalcRejection extends RuntimeException {
    public CalcRejection(String code) {
        super(code);
    }
}
