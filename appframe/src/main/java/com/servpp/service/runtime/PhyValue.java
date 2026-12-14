package com.servpp.service.runtime;

/** Reads one external value named by generated PHY code. No template or binding is interpreted here. */
public final class PhyValue {
    private PhyValue() { }

    public static String prop(String key, String defaultValue) {
        String value = System.getProperty(key);
        if (value == null) value = System.getenv(key);
        if (value == null) value = System.getenv(key.replace('.', '_').replace('-', '_').toUpperCase(java.util.Locale.ROOT));
        return value == null ? defaultValue : value;
    }
}
