package com.orgask.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** ADR-0024 AC14: what may be shown of a part a model says it copied from the question. */
class QuestionPartTest {

    private static final String QUESTION = "Is checkout ready? Also, who orders the laptops?";

    @Test
    void returnsTheWordsOfTheQuestionWhateverTheCaseSpacesAndPunctuation() {
        assertThat(QuestionPart.copiedFrom(QUESTION, "Who orders  the laptops")).contains("who orders the laptops");
        assertThat(QuestionPart.copiedFrom(QUESTION, "who orders the laptops?")).contains("who orders the laptops?");
        assertThat(QuestionPart.copiedFrom(QUESTION, " 'IS CHECKOUT READY' ")).contains("Is checkout ready");
    }

    @Test
    void nothingTheModelWroteIsReturned() {
        assertThat(QuestionPart.copiedFrom(QUESTION, "who orders\u0000 the laptops <!>")).contains("who orders the laptops");
        assertThat(QuestionPart.copiedFrom(QUESTION, "who orders the laptops <!channel>")).isEmpty();
    }

    @Test
    void symbolsComeFromTheQuestion() {
        assertThat(QuestionPart.copiedFrom("Do we use C++? And why?", "Do we use C#")).contains("Do we use C");
        assertThat(QuestionPart.copiedFrom("Do we use C++? And why?", "do we use c++?")).contains("Do we use C++?");
        assertThat(QuestionPart.copiedFrom("Who knows Go, and who knows .NET?", "who knows .NET"))
                .contains("who knows .NET");
    }

    @Test
    void onlyWholeWordsAreACopy() {
        assertThat(QuestionPart.copiedFrom("Is checkout ready?", "check")).isEmpty();
        assertThat(QuestionPart.copiedFrom("Is the checkout or the check ready?", "check ready")).contains("check ready");
    }

    @Test
    void worksInScriptsWithoutSpacesAndWithCombiningMarks() {
        assertThat(QuestionPart.copiedFrom("前端准备好了吗以及谁订购笔记本电脑", "谁订购笔记本电脑")).contains("谁订购笔记本电脑");
        assertThat(QuestionPart.copiedFrom("ระบบพร้อมไหมและใครสั่งซื้อแล็ปท็อป", "ใครสั่งซื้อแล็ปท็อป")).contains("ใครสั่งซื้อแล็ปท็อป");
        assertThat(QuestionPart.copiedFrom("क्या चेकआउट तैयार है? लैपटॉप कौन मंगाता है?", "लैपटॉप कौन मंगाता है"))
                .contains("लैपटॉप कौन मंगाता है");
    }

    @Test
    void otherWordsOrNoWordsAreNoCopy() {
        assertThat(QuestionPart.copiedFrom(QUESTION, "The CFO is leaving in May")).isEmpty();
        assertThat(QuestionPart.copiedFrom(QUESTION, " ?! ")).isEmpty();
        assertThat(QuestionPart.copiedFrom("", "who")).isEmpty();
    }
}
