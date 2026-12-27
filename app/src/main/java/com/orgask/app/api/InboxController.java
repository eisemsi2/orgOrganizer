package com.orgask.app.api;

import com.orgask.orchestration.ClaimAction;
import com.orgask.orchestration.DraftView;
import com.orgask.orchestration.HumanTaskService;
import com.orgask.orchestration.HumanTaskView;
import com.orgask.orchestration.ReviewView;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The caller's open requests (the web fallback for chat): questions to answer (FR-C1) and held answers to review
 * (ADR-0022).
 */
@RestController
@RequestMapping("/api/v0/inbox")
class InboxController {

    private final HumanTaskService humans;

    InboxController(HumanTaskService humans) {
        this.humans = humans;
    }

    /** @param decline optional; true sends {@code answer} as the reason for declining */
    record AnswerRequest(String answer, Boolean decline) {}

    /** @param answer the statement that goes up instead of the held claims the reviewer can see */
    record RewriteRequest(String answer) {}

    /**
     * @param groups by group id from the review: {@code approve}, {@code summary} or {@code withhold} (ADR-0025 §8a)
     * @param claims per held statement, overriding its group: {@code {"claimId", "action": approve|summary|rewrite|withhold,
     *               "text"}}
     */
    record ClaimsRequest(Map<String, String> groups, List<ClaimAction> claims) {}

    @GetMapping
    List<HumanTaskView> inbox(Caller caller) {
        return humans.inbox(caller.tenant(), caller.user());
    }

    /** Accepted for processing: the case shows the answer once the workflow has stored it. */
    @PostMapping("/{requestId}/answer")
    ResponseEntity<Void> answer(Caller caller, @PathVariable UUID requestId, @RequestBody AnswerRequest request) {
        humans.answer(caller.tenant(), caller.user(), requestId, request.answer(), Boolean.TRUE.equals(request.decline()));
        return ResponseEntity.accepted().build();
    }

    /** A hybrid node's draft (to approve) or notes (L1), with every claim and its label (ADR-0023 §5). */
    @GetMapping("/{requestId}/draft")
    DraftView draft(Caller caller, @PathVariable UUID requestId) {
        return humans.draft(caller.tenant(), caller.user(), requestId);
    }

    /** The held answer: the claims the caller may see, with the model's confidence per conflict. */
    @GetMapping("/{requestId}/review")
    ReviewView review(Caller caller, @PathVariable UUID requestId) {
        return humans.review(caller.tenant(), caller.user(), requestId);
    }

    /**
     * Accepted for processing: the held answer (a review) or the hybrid node's draft goes up as is once the workflow
     * has recorded the decision.
     */
    @PostMapping("/{requestId}/approve")
    ResponseEntity<Void> approve(Caller caller, @PathVariable UUID requestId) {
        humans.approve(caller.tenant(), caller.user(), requestId);
        return ResponseEntity.accepted().build();
    }

    /** Accepted for processing: the caller's statement goes up instead of the held claims they can see. */
    @PostMapping("/{requestId}/rewrite")
    ResponseEntity<Void> rewrite(Caller caller, @PathVariable UUID requestId, @RequestBody RewriteRequest request) {
        humans.rewrite(caller.tenant(), caller.user(), requestId, request.answer());
        return ResponseEntity.accepted().build();
    }

    /**
     * Accepted for processing: a review that holds tool data (ADR-0025 §5), decided statement by statement. Held
     * statements left out are withheld. 409 for a review decided as a whole.
     */
    @PostMapping("/{requestId}/claims")
    ResponseEntity<Void> decideClaims(Caller caller, @PathVariable UUID requestId,
            @RequestBody ClaimsRequest request) {
        humans.decideClaims(caller.tenant(), caller.user(), requestId, request == null ? null : request.groups(),
                request == null ? null : request.claims());
        return ResponseEntity.accepted().build();
    }
}
