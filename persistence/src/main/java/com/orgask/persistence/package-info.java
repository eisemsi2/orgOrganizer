/**
 * Database access. Every query against tenant-scoped tables runs inside
 * {@link com.orgask.persistence.TenantTransactions}, which sets the
 * row-level-security context ({@code app.tenant_id}) for the transaction.
 */
package com.orgask.persistence;
