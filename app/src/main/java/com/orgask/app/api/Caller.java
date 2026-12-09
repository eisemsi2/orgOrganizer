package com.orgask.app.api;

import com.orgask.core.TenantId;
import com.orgask.core.UserId;

/** The authenticated user making a request. */
public record Caller(TenantId tenant, UserId user) {}
