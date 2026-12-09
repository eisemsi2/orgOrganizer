package com.orgask.app.api;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * DEVELOPMENT ONLY: trust the {@code X-OrgAsk-Tenant} and {@code X-OrgAsk-User} headers as the caller's
 * identity. Anyone who can reach the API can then act as any user. Off by default; replaced by OIDC login
 * (Phase 1). Never enable it on a reachable deployment.
 */
@ConfigurationProperties("orgask.security.dev-identity")
public record DevIdentityProperties(@DefaultValue("false") boolean enabled) {}
