package com.orgask.channel.slack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Untrusted text for Slack's {@code mrkdwn} (ADR-0020). Questions, answers and model output are written by people
 * or models; unescaped, {@code <!channel>} would notify a whole channel and {@code <https://x|y>} would hide a link.
 * Text objects carrying such text are also sent with {@code verbatim: true}, so Slack doesn't auto-link or
 * auto-mention bare {@code @here}, {@code #channel} or URLs.
 */
public final class SlackText {

    /** Slack's limit for the text of one section block and for a plain-text input. */
    public static final int MAX_SECTION = 3000;

    private SlackText() {}

    /** Escapes the three characters Slack uses for mentions, links and dates. */
    public static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * The text escaped and split into pieces of at most {@code max} characters each, preferring to break after a
     * newline or a space, and never inside an escape sequence or a surrogate pair.
     */
    public static List<String> chunks(String text, int max) {
        int[] codePoints = text.codePoints().toArray();
        String[] atoms = new String[codePoints.length];
        for (int i = 0; i < codePoints.length; i++) {
            atoms[i] = escape(Character.toString(codePoints[i]));
        }
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < atoms.length) {
            int length = 0;
            int end = start;
            int newline = -1;
            int space = -1;
            while (end < atoms.length && length + atoms[end].length() <= max) {
                length += atoms[end].length();
                if (codePoints[end] == '\n') {
                    newline = end;
                } else if (codePoints[end] == ' ') {
                    space = end;
                }
                end++;
            }
            if (end < atoms.length) {
                if (end == start) {
                    end = start + 1;   // a single escape longer than max: send it alone rather than loop forever
                } else if (newline >= 0) {
                    end = newline + 1;
                } else if (space >= 0) {
                    end = space + 1;
                }
            }
            chunks.add(String.join("", Arrays.asList(atoms).subList(start, end)));
            start = end;
        }
        return chunks;
    }

    /** The original text of an escaped chunk. */
    static String unescape(String escaped) {
        return escaped.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** The length of the original text an escaped chunk came from. */
    static int unescapedLength(String escaped) {
        return unescape(escaped).length();
    }
}
