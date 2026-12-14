package com.orgask.app.api;

import com.orgask.orchestration.CaseTimeoutView;
import com.orgask.orchestration.TenantSettingsService;
import java.time.Duration;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tenant-wide settings, for tenant admins (others get 404). */
@RestController
@RequestMapping("/api/v0/tenant")
class TenantSettingsController {

    private final TenantSettingsService settings;

    TenantSettingsController(TenantSettingsService settings) {
        this.settings = settings;
    }

    /** @param timeout ISO-8601 duration, 1 minute to 30 days */
    record CaseTimeoutRequest(Duration timeout) {}

    /** How long a case asked without a timeout runs (ADR-0022 §6). */
    @GetMapping("/case-timeout")
    CaseTimeoutView caseTimeout(Caller caller) {
        return settings.defaultCaseTimeout(caller.tenant(), caller.user());
    }

    @PutMapping("/case-timeout")
    CaseTimeoutView setCaseTimeout(Caller caller, @RequestBody CaseTimeoutRequest request) {
        return settings.setDefaultCaseTimeout(caller.tenant(), caller.user(), request.timeout());
    }

    /** Back to 3 days. */
    @DeleteMapping("/case-timeout")
    CaseTimeoutView clearCaseTimeout(Caller caller) {
        return settings.clearDefaultCaseTimeout(caller.tenant(), caller.user());
    }
}
