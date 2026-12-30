package com.orgask.orchestration.charters;

/** What comes after a review: tested changes, or first the decisions that they depend on. */
public sealed interface Step permits Suggestions, Undecided {}
