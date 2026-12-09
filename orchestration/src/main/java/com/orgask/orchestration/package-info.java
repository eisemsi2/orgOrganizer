/**
 * Case orchestration (ADR-0007). A case is a Temporal workflow; each node's task is a child workflow that
 * routes the question, then delegates to other nodes and aggregates their answers, asks the node's human
 * (with SLA reminders and escalation), lets the node's agent answer, or declines. All database and SpiceDB
 * access happens in {@link com.orgask.orchestration.workflow.CaseActivities}.
 */
package com.orgask.orchestration;
