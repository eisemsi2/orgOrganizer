/**
 * Read access to the org graph: nodes, current holders, bindings and charters. All methods take the
 * caller's tenant-scoped {@link org.springframework.jdbc.core.simple.JdbcClient} so reads join the
 * caller's transaction and row-level security.
 */
package com.orgask.graph;
