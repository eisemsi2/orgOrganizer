package com.orgask.orchestration;

/**
 * What a tool-derived claim rests on (ADR-0025 §4), shown to the holder who decides on it: the call the agent made and
 * the passage of its output the claim quotes. Tool output is untrusted text: show it as text, never render it.
 *
 * @param arguments the call's arguments as JSON
 * @param quote     the passage of the output the claim cites, checked by the database to appear in it
 */
public record EvidenceView(String server, String tool, String arguments, String quote) {}
