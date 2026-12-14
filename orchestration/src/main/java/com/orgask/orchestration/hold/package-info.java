/**
 * Aggregation holds (ADR-0022): when a node's aggregated answer waits for its owner's review, and what happens
 * then. Plain Java, no Temporal: the workflow drives {@link com.orgask.orchestration.hold.HoldMachine} and runs the
 * effects it returns as activities.
 */
package com.orgask.orchestration.hold;
