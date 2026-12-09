package com.orgask.app.api;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
class WebConfiguration implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(WebConfiguration.class);

    private final DevIdentityProperties devIdentity;

    WebConfiguration(DevIdentityProperties devIdentity) {
        this.devIdentity = devIdentity;
        if (devIdentity.enabled()) {
            log.warn("orgask.security.dev-identity.enabled=true: callers choose their identity with headers. "
                    + "Development only; never expose this instance.");
        }
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CallerResolver(devIdentity));
    }
}
