package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** ADR-0036: what counts as saying the words. */
class WordsTest {

    @Test
    void capitalLettersSpacesAndLineBreaksDontMatter() {
        Words words = new Words(" ring  IDA,\n0151 234 ");

        assertThat(words.in("At night, ring Ida, 0151\n  234.")).isTrue();
        assertThat(words.in("ring Ida, 0151-234")).isFalse();
        assertThat(new Words("Zoe\u0308 Berg").in("ZO\u00cb\u00a0BERG")).as("typed and pasted letters and spaces look the same").isTrue();
        assertThatThrownBy(() -> new Words(" \n ")).as("everything would say that").isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyWholeWordsCountAndTheOthersAreNamed() {
        Words ida = new Words("ida");

        for (String says : new String[] {"Ida", "Ida's shifts", "(ida)", "open on Friday, ring Ida"}) {
            assertThat(ida.in(says)).as(says).isTrue();
        }
        assertThat(ida.in("Friday, Frida, Idas Nummer")).isFalse();
        assertThat(ida.inside("Friday, Ida, Frida, Idas Nummer")).containsExactly("Friday", "Frida", "Idas");
        assertThat(new Words("0151 234").in("0151 2345")).as("another number").isFalse();
        assertThat(new Words("+49 151").in("Tel+49 151")).as("a word can't go on before a sign").isTrue();
        assertThat(new Words("a.c").in("abc")).isFalse();
    }

    @Test
    void theQuoteShowsWhereTheWordsAre() {
        assertThat(new Words("ida").quote(List.of("x", "open on Friday,\nring Ida", "Ida"))).isEqualTo("open on Friday, ring Ida");
        assertThat(new Words("ida").quote(List.of("on Friday " + "and so on ".repeat(9) + "ring Ida"))).as("not where it's only inside a word").endsWith("so on ring Ida");
        assertThat(new Words("0151 234").quote(List.of("orders, delivery times, invoices, and at night ring Ida at 0151 234, but never on a Sunday in the summer")))
                .isEqualTo("… and at night ring Ida at 0151 234, but never on a Sunday in the …");
    }
}
