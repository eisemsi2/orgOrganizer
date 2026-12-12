package com.orgask.llm;

/** Placing untrusted text (questions, charters, answers) inside the delimited elements of a prompt. */
public final class PromptText {

    private PromptText() {}

    /** Escapes markup so user text cannot close or open the elements that delimit it. */
    public static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
