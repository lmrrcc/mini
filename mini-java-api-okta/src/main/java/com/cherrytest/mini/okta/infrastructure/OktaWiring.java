package com.cherrytest.mini.okta.infrastructure;

import com.cherrytest.mini.okta.application.OktaService;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Map;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.support.GenericApplicationContext;

public final class OktaWiring {
    private final OktaSettings settings;
    private final OktaService service;

    private OktaWiring(OktaSettings settings, OktaService service) {
        this.settings = settings;
        this.service = service;
    }

    public static OktaWiring create(Map<String, String> environment) {
        OktaSettings settings = OktaSettings.from(environment);
        OktaService service = new OktaService(
                settings.policy(), NimbusTokenSigner.create(settings.signingKey()), Clock.systemUTC(), new SecureRandom());
        return new OktaWiring(settings, service);
    }

    public void register(GenericApplicationContext context) {
        context.registerBean(OktaService.class, () -> service);
        context.registerBean("securityHeaders", FilterRegistrationBean.class, () -> {
            FilterRegistrationBean<SecurityHeaders> registration =
                    new FilterRegistrationBean<>(new SecurityHeaders(settings.https()));
            registration.setOrder(0);
            return registration;
        });
    }
}
