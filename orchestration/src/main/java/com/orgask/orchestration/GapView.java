package com.orgask.orchestration;

import java.util.List;

/**
 * A gap as the REST API shows it (ADR-0024): {@code reason} as stored, e.g. {@code timed_out}.
 *
 * @param text what wasn't covered, or why the node didn't answer; may be empty
 */
public record GapView(String node, String reason, String text) {

    public static List<GapView> of(List<Gap> gaps) {
        return gaps.stream().map(gap -> new GapView(gap.node(), gap.reason().dbValue(), gap.text())).toList();
    }
}
