package dev.webfx.stack.db.datasource;

/**
 * How a connection to the database uses TLS, with libpq's names for it (its {@code sslmode}).
 *
 * <p>Only {@link #VERIFY_CA} and {@link #VERIFY_FULL} check who the server is: the server's certificate must be
 * signed by a CA in the file {@link ConnectionDetails#getSslRootCertPath()} names, and with {@link #VERIFY_FULL}
 * it must also name the host connected to. {@link #PREFER} and {@link #REQUIRE} encrypt but accept any
 * certificate, so they protect against someone listening, not against someone in the middle.
 *
 * <p>{@link #DEFAULT} ({@link #PREFER}) is what every connection did before this setting existed, so a
 * configuration that does not mention it behaves as before - a local PostgreSQL without TLS keeps working.
 *
 * <p>The constant names are those of the Vert.x Postgres client's {@code SslMode}, so a connected provider maps
 * one to the other by name.
 */
public enum DatabaseSslMode {

    /** No TLS. */
    DISABLE("disable"),
    /** TLS when the server offers it, plaintext otherwise; the certificate is not checked. */
    PREFER("prefer"),
    /** TLS or no connection; the certificate is not checked. */
    REQUIRE("require"),
    /** TLS, and the certificate must chain to a trusted CA; its host name is not checked. */
    VERIFY_CA("verify-ca"),
    /** TLS, the certificate must chain to a trusted CA and name the host connected to. */
    VERIFY_FULL("verify-full");

    public static final DatabaseSslMode DEFAULT = PREFER;

    // Spelled out rather than derived from name() with toLowerCase(), which depends on the default locale
    private final String configValue;

    DatabaseSslMode(String configValue) {
        this.configValue = configValue;
    }

    /** True when the server's certificate is checked against the CA file, so the connection needs one. */
    public boolean verifiesCertificate() {
        return this == VERIFY_CA || this == VERIFY_FULL;
    }

    /** True when the certificate must also name the host connected to. */
    public boolean verifiesHostName() {
        return this == VERIFY_FULL;
    }

    /** libpq's spelling, as written in configuration: {@code disable}, {@code prefer}, ... {@code verify-full}. */
    public String toConfigValue() {
        return configValue;
    }

    /**
     * Reads a mode as written in configuration. Missing or blank means {@link #DEFAULT} - the deployed configuration
     * is rendered through envsubst, where an unset variable becomes an empty value, not an absent key. Otherwise the
     * value must be one of libpq's names (any case, '_' accepted for '-'); anything else is refused rather than
     * guessed, so the caller decides what an unreadable setting means.
     *
     * @throws IllegalArgumentException for a value that names no mode
     */
    public static DatabaseSslMode parse(String value) {
        if (value == null || value.trim().isEmpty())
            return DEFAULT;
        String normalised = value.trim().replace('_', '-');
        for (DatabaseSslMode mode : values())
            if (mode.configValue.equalsIgnoreCase(normalised)) // per character, independent of the default locale
                return mode;
        throw new IllegalArgumentException("Unknown database sslMode '" + value
            + "' (expected disable, prefer, require, verify-ca or verify-full)");
    }
}
