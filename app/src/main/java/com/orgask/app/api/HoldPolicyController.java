package com.orgask.app.api;

import com.orgask.orchestration.HoldPolicyService;
import com.orgask.orchestration.HoldPolicySettings;
import com.orgask.orchestration.HoldPolicyView;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * When a node's merged answer waits for its holder's review (ADR-0022 §1). A node's policy: its holder and the
 * managers above it. The tenant default: tenant admins. Every call returns the policy that applies afterwards.
 */
@RestController
class HoldPolicyController {

    private final HoldPolicyService policies;

    HoldPolicyController(HoldPolicyService policies) {
        this.policies = policies;
    }

    @GetMapping("/api/v0/nodes/{nodeId}/hold-policy")
    HoldPolicyView nodePolicy(Caller caller, @PathVariable UUID nodeId) {
        return policies.nodePolicy(caller.tenant(), caller.user(), nodeId);
    }

    @PutMapping("/api/v0/nodes/{nodeId}/hold-policy")
    HoldPolicyView setNodePolicy(Caller caller, @PathVariable UUID nodeId, @RequestBody HoldPolicySettings settings) {
        return policies.setNodePolicy(caller.tenant(), caller.user(), nodeId, settings);
    }

    /** The node follows the tenant default again. */
    @DeleteMapping("/api/v0/nodes/{nodeId}/hold-policy")
    HoldPolicyView clearNodePolicy(Caller caller, @PathVariable UUID nodeId) {
        return policies.clearNodePolicy(caller.tenant(), caller.user(), nodeId);
    }

    @GetMapping("/api/v0/tenant/hold-policy")
    HoldPolicyView tenantDefault(Caller caller) {
        return policies.tenantDefault(caller.tenant(), caller.user());
    }

    @PutMapping("/api/v0/tenant/hold-policy")
    HoldPolicyView setTenantDefault(Caller caller, @RequestBody HoldPolicySettings settings) {
        return policies.setTenantDefault(caller.tenant(), caller.user(), settings);
    }

    @DeleteMapping("/api/v0/tenant/hold-policy")
    HoldPolicyView clearTenantDefault(Caller caller) {
        return policies.clearTenantDefault(caller.tenant(), caller.user());
    }
}
