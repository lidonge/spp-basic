package com.servpp.service.runtime;

import java.util.function.Supplier;

/**
 * The caller's locale for the current request. Locale is application execution context; the translated constant
 * values themselves are emitted by the compiler as typed code at each use, so nothing is configured or looked up here.
 */
public final class InternationalizedConstants {
    private static final ThreadLocal<String> LOCALE = new ThreadLocal<>();
    private InternationalizedConstants() { }
    /** The current request locale, or the empty string when the caller named none. */
    public static String locale() {
        String locale = LOCALE.get();
        return locale == null ? "" : locale;
    }
    public static <T> T withLocale(String locale, Supplier<T> action) {
        String previous = LOCALE.get();
        if (locale == null || locale.isBlank()) LOCALE.remove(); else LOCALE.set(locale.replace('_','-'));
        try { return action.get(); }
        finally { if (previous == null) LOCALE.remove(); else LOCALE.set(previous); }
    }
}
