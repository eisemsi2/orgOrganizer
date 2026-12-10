package com.orgask.app.api;

import com.orgask.orchestration.HumanTaskService;
import com.orgask.orchestration.HumanTaskView;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's open questions (the web fallback for chat, FR-C1). */
@RestController
@RequestMapping("/api/v0/inbox")
class InboxController {

    private final HumanTaskService humans;

    InboxController(HumanTaskService humans) {
        this.humans = humans;
    }

    /** @param decline optional; true sends {@code answer} as the reason for declining */
    record AnswerRequest(String answer, Boolean decline) {}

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
}
