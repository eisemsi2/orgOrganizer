/**
 * Database access. Every query against tenant-scoped tables runs inside
 * {@link io.github.eisemsi2.orgorganizer.persistence.TenantTransactions}, which sets the
 * row-level-security context ({@code app.tenant_id}) for the transaction.
 */
package io.github.eisemsi2.orgorganizer.persistence;
