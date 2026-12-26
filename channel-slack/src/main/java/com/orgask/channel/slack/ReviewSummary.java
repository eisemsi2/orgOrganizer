package com.orgask.channel.slack;

import java.time.Instant;

/**
 * What a review notice says about a hold (ADR-0022): counts and times, never the claims. Read from the hold when the
 * notice goes out, so it needs no SpiceDB check; the claims are shown in the Review modal, checked at click time.
 *
 * @param heldClaims   how many statements are held
 * @param conflicts    how many conflicts the aggregation reported
 * @param onTimeout    what happens if nobody decides ({@code release_marked}, {@code withhold_held}, {@code withhold_all})
 * @param windowEndsAt when that happens
 */
public record ReviewSummary(int heldClaims, int conflicts, String onTimeout, Instant windowEndsAt, boolean toolData) {

    public ReviewSummary(int heldClaims, int conflicts, String onTimeout, Instant windowEndsAt) {
        this(heldClaims, conflicts, onTimeout, windowEndsAt, false);
    }
}
