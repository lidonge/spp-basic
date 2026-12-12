package com.servpp.service.transaction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The PHY {@code config} keys of a QService quantum store and their static validation. Basic validates the
 * configuration; the QService client that uses it (transport security, HTTP) is in spp-distributed.
 */
public final class QServiceClientConfig {
    /** PHY {@code config} keys of the QService settlement technical service. */
    public static final List<String> CONFIG_KEYS = List.of("insecure", "tlsKeyStore", "tlsKeyStoreType",
            "tlsKeyStorePasswordFile", "tlsTrustStore", "tlsTrustStoreType", "tlsTrustStorePasswordFile", "tokenFile");

    private QServiceClientConfig() { }

    /** Static validation of the config keys; reads no file. */
    public static List<String> configErrors(Map<String, String> config) {
        List<String> errors = new ArrayList<>();
        String insecure = value(config, "insecure");
        if (config.containsKey("insecure") && (insecure == null
                || !(insecure.equalsIgnoreCase("true") || insecure.equalsIgnoreCase("false"))))
            errors.add("config insecure must be true or false.");
        boolean security = false;
        for (String key : CONFIG_KEYS) {
            if (key.equals("insecure")) continue;
            if (config.containsKey(key) && !present(config, key)) errors.add("config " + key + " must not be blank when declared.");
            security |= present(config, key);
        }
        if (flag(config, "insecure") && security)
            errors.add("config insecure = true excludes the TLS settings and tokenFile.");
        if (present(config, "tlsKeyStore") && !present(config, "tlsKeyStorePasswordFile"))
            errors.add("config tlsKeyStore requires tlsKeyStorePasswordFile.");
        if (present(config, "tlsTrustStore") && !present(config, "tlsTrustStorePasswordFile"))
            errors.add("config tlsTrustStore requires tlsTrustStorePasswordFile.");
        if (!present(config, "tlsKeyStore") && (present(config, "tlsKeyStorePasswordFile") || present(config, "tlsKeyStoreType")))
            errors.add("config tlsKeyStorePasswordFile and tlsKeyStoreType require tlsKeyStore.");
        if (!present(config, "tlsTrustStore") && (present(config, "tlsTrustStorePasswordFile") || present(config, "tlsTrustStoreType")))
            errors.add("config tlsTrustStorePasswordFile and tlsTrustStoreType require tlsTrustStore.");
        return errors;
    }

    private static boolean present(Map<String, String> config, String key) {
        String value = config.get(key);
        return value != null && !value.isBlank();
    }

    private static boolean flag(Map<String, String> config, String key) {
        return "true".equalsIgnoreCase(value(config, key));
    }

    private static String value(Map<String, String> config, String key) {
        String value = config.get(key);
        return value == null || value.isBlank() ? null : value.trim();
    }
}
