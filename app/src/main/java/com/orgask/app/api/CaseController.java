package com.orgask.app.api;

import com.orgask.orchestration.CaseService;
import com.orgask.orchestration.CaseView;
import com.orgask.orchestration.workflow.CaseLimits;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Ask questions and follow their cases. Version 0: shapes may change until the first release. */
@RestController
@RequestMapping("/api/v0/cases")
class CaseController {

    private final CaseService cases;

    CaseController(CaseService cases) {
        this.cases = cases;
    }

    /**
     * @param maxDepth  optional, default 4
     * @param maxFanOut optional, default 8
     * @param timeout   optional ISO-8601 duration, default the tenant's (P3D unless an admin changed it)
     * @param humanSla  optional ISO-8601 duration, default PT4H, or the timeout if that is shorter
     */
    record AskRequest(UUID originNodeId, String question, Integer maxDepth, Integer maxFanOut, Duration timeout,
            Duration humanSla) {

        CaseLimits limits(CaseLimits defaults) {
            long timeoutMillis = timeout != null ? timeout.toMillis() : defaults.timeoutMillis();
            return new CaseLimits(
                    maxDepth != null ? maxDepth : defaults.maxDepth(),
                    maxFanOut != null ? maxFanOut : defaults.maxFanOut(),
                    timeoutMillis,
                    humanSla != null ? humanSla.toMillis() : Math.min(defaults.humanSlaMillis(), timeoutMillis));
        }
    }

    @PostMapping
    ResponseEntity<Map<String, UUID>> ask(Caller caller, @RequestBody AskRequest request) {
        if (request.originNodeId() == null) {
            throw new IllegalArgumentException("originNodeId is required");
        }
        UUID caseId = cases.ask(caller.tenant(), caller.user(), request.originNodeId(), request.question(),
                request.limits(cases.defaultLimits(caller.tenant())));
        return ResponseEntity.accepted().location(URI.create("/api/v0/cases/" + caseId)).body(Map.of("caseId", caseId));
    }

    @GetMapping("/{caseId}")
    CaseView view(Caller caller, @PathVariable UUID caseId) {
        return cases.view(caller.tenant(), caller.user(), caseId);
    }
}
