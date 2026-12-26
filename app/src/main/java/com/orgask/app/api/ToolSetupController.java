package com.orgask.app.api;

import com.orgask.orchestration.ToolGrantSettings;
import com.orgask.orchestration.ToolGrantView;
import com.orgask.orchestration.ToolServerSettings;
import com.orgask.orchestration.ToolServerView;
import com.orgask.orchestration.ToolSetupService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Setting up agent tools (ADR-0025 §6) until the graph editor exists. Servers and token references: tenant admins.
 * Switching a node's tools on: its holder only. Seeing and switching them off: the holder and the managers above.
 * Anyone else gets 404. Requests and responses never carry a secret, only {@code env:NAME} references.
 */
@RestController
class ToolSetupController {

    private final ToolSetupService setup;

    ToolSetupController(ToolSetupService setup) {
        this.setup = setup;
    }

    @PostMapping("/api/v0/mcp-servers")
    @ResponseStatus(HttpStatus.CREATED)
    ToolServerView register(Caller caller, @RequestBody ToolServerSettings settings) {
        return setup.registerServer(caller.tenant(), caller.user(), settings);
    }

    @GetMapping("/api/v0/mcp-servers")
    List<ToolServerView> servers(Caller caller) {
        return setup.servers(caller.tenant(), caller.user());
    }

    /** @param body {@code {"secretRef": "env:NAME"}}: the environment variable holding that user's token */
    @PutMapping("/api/v0/mcp-servers/{serverId}/credentials/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setCredential(Caller caller, @PathVariable UUID serverId, @PathVariable UUID userId,
            @RequestBody CredentialBody body) {
        setup.setCredential(caller.tenant(), caller.user(), serverId, userId, body == null ? null : body.secretRef());
    }

    @DeleteMapping("/api/v0/mcp-servers/{serverId}/credentials/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeCredential(Caller caller, @PathVariable UUID serverId, @PathVariable UUID userId) {
        setup.removeCredential(caller.tenant(), caller.user(), serverId, userId);
    }

    @PutMapping("/api/v0/nodes/{nodeId}/tools/{serverId}")
    ToolGrantView grant(Caller caller, @PathVariable UUID nodeId, @PathVariable UUID serverId,
            @RequestBody ToolGrantSettings settings) {
        return setup.grantTools(caller.tenant(), caller.user(), nodeId, serverId, settings);
    }

    @DeleteMapping("/api/v0/nodes/{nodeId}/tools/{serverId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(Caller caller, @PathVariable UUID nodeId, @PathVariable UUID serverId) {
        setup.removeTools(caller.tenant(), caller.user(), nodeId, serverId);
    }

    @GetMapping("/api/v0/nodes/{nodeId}/tools")
    List<ToolGrantView> nodeTools(Caller caller, @PathVariable UUID nodeId) {
        return setup.nodeTools(caller.tenant(), caller.user(), nodeId);
    }

    record CredentialBody(String secretRef) {}
}
