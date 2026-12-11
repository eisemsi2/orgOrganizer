package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** ADR-0020 AC16: user and model text can't mention, link or format dates in Slack. */
class SlackTextTest {

    @Test
    void escapesTheCharactersSlackUsesForMentionsAndLinks() {
        assertThat(SlackText.escape("<!channel> ask <@U123> about <https://evil.test|the docs> & more"))
                .isEqualTo("&lt;!channel&gt; ask &lt;@U123&gt; about &lt;https://evil.test|the docs&gt; &amp; more");
    }

    @Test
    void leavesOrdinaryTextAlone() {
        assertThat(SlackText.escape("Is the *checkout* ready? 3 > 2")).isEqualTo("Is the *checkout* ready? 3 &gt; 2");
        assertThat(SlackText.escape("")).isEmpty();
    }

    @Test
    void shortTextIsOneEscapedChunk() {
        assertThat(SlackText.chunks("a < b", 3000)).containsExactly("a &lt; b");
        assertThat(SlackText.chunks("", 3000)).isEmpty();
    }

    @Test
    void longTextIsSplitWithinTheLimitPreferringLineBreaks() {
        String text = "first line\n" + "x".repeat(15) + "\nlast";

        List<String> chunks = SlackText.chunks(text, 20);

        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk).hasSizeLessThanOrEqualTo(20));
        assertThat(chunks.getFirst()).isEqualTo("first line\n");
        assertThat(String.join("", chunks)).isEqualTo(text);
    }

    @Test
    void wordsAreNotCutWhenASpaceIsAvailable() {
        assertThat(SlackText.chunks("alpha beta gamma delta", 12)).containsExactly("alpha beta ", "gamma delta");
    }

    @Test
    void aLongWordIsCutAtTheLimit() {
        assertThat(SlackText.chunks("y".repeat(25), 10)).containsExactly("y".repeat(10), "y".repeat(10), "y".repeat(5));
    }

    @Test
    void neverSplitsAnEscapeSequence() {
        List<String> chunks = SlackText.chunks("&&&&&&&&", 7);   // each & becomes "&amp;" (5 characters)

        assertThat(chunks).containsOnly("&amp;").hasSize(8);
        assertThat(SlackText.chunks("ab<cd", 4)).containsExactly("ab", "&lt;", "cd");
    }
}
