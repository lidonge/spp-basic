package com.servpp.pushdown;

/** A program or deployment rule failed. Path identifies a wire node or the source span. */
public final class PushdownException extends IllegalArgumentException {
    private final String code;
    private final String path;
    private final String detail;

    public PushdownException(String code, String path, String detail) {
        super(path + " [SPP_PUSHDOWN_" + code + "] " + detail);
        this.code = "SPP_PUSHDOWN_" + code;
        this.path = path;
        this.detail = detail;
    }

    public String code() { return code; }
    public String path() { return path; }
    public String detail() { return detail; }
}
