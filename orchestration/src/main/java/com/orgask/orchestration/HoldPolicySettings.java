package com.orgask.orchestration;

import java.time.Duration;
import java.util.List;

/**
 * A hold policy as a caller sets it (ADR-0022 §1). Values are the lower-case names the API and the database use.
 *
 * @param holdWhen  conditions that hold the answer, e.g. {@code ["conflict"]}; empty means never hold; required
 * @param onTimeout {@code release_marked}, {@code withhold_held} or {@code withhold_all}; null means each condition's
 *                  own default
 * @param reserve   time kept back for the review, 1 minute to 30 days; null means 4 hours
 */
public record HoldPolicySettings(List<String> holdWhen, String onTimeout, Duration reserve) {}
