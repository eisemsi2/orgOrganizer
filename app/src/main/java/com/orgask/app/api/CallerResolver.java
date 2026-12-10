package com.orgask.app.api;

import com.orgask.core.TenantId;
import com.orgask.core.UserId;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.server.ResponseStatusException;

/** Resolves {@link Caller} parameters. Until OIDC exists, only the development identity headers work. */
final class CallerResolver implements HandlerMethodArgumentResolver {

    static final String TENANT_HEADER = "X-OrgAsk-Tenant";
    static final String USER_HEADER = "X-OrgAsk-User";

    private final DevIdentityProperties devIdentity;

    CallerResolver(DevIdentityProperties devIdentity) {
        this.devIdentity = devIdentity;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == Caller.class;
    }

    @Override
    public Caller resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
            NativeWebRequest request, WebDataBinderFactory binderFactory) {
        if (!devIdentity.enabled()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "authentication is not configured");
        }
        String tenant = request.getHeader(TENANT_HEADER);
        String user = request.getHeader(USER_HEADER);
        if (tenant == null || user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "send the " + TENANT_HEADER + " and " + USER_HEADER + " headers");
        }
        try {
            return new Caller(TenantId.of(tenant), UserId.of(user));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "malformed identity headers");
        }
    }
}
