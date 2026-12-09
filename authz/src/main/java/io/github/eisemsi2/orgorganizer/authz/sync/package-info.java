/**
 * Keeps SpiceDB in step with Postgres. Triggers write "resync object X" rows to {@code authz_outbox};
 * {@link io.github.eisemsi2.orgorganizer.authz.sync.AuthzOutboxRelay} compares the desired relationships
 * ({@code authz_relationships} view) with SpiceDB and writes the difference. See db/README.md, section 4.
 */
package io.github.eisemsi2.orgorganizer.authz.sync;
