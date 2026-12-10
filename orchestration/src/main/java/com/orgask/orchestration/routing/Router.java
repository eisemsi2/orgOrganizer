package com.orgask.orchestration.routing;

/** Decides what a node does with a question. Implementations must not perform authorization; callers do. */
public interface Router {

    Routed route(RoutingContext context);
}
