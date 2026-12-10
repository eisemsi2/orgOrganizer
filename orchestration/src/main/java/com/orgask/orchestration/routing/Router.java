package com.orgask.orchestration.routing;

/** Decides what a node does with a question. Implementations must not perform authorization; callers do. */
public interface Router {

    RoutingDecision route(RoutingContext context);
}
