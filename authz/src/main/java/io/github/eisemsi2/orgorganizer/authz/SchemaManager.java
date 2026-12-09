package io.github.eisemsi2.orgorganizer.authz;

/** Reads and writes the SpiceDB schema. */
public interface SchemaManager {

    /** The schema currently stored in SpiceDB, or an empty string if none. */
    String readSchema();

    /**
     * Writes {@code schemaText} unless SpiceDB already holds exactly this text.
     *
     * @return whether the schema was written
     */
    boolean ensureSchema(String schemaText);
}
