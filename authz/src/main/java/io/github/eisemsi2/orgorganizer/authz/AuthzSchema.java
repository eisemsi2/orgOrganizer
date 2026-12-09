package io.github.eisemsi2.orgorganizer.authz;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** The authorization schema (authz/schema.zed), packaged as a classpath resource at build time. */
public final class AuthzSchema {

    public static final String RESOURCE = "authz/schema.zed";

    private AuthzSchema() {}

    public static String text() {
        try (InputStream in = AuthzSchema.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing classpath resource " + RESOURCE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
