package com.cherrytest.mini.okta;

import com.cherrytest.mini.okta.infrastructure.OktaSettings;
import com.cherrytest.mini.okta.infrastructure.OktaWiring;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

@SpringBootApplication
@OpenAPIDefinition(info = @Info(title = "mini-java-api-okta", version = "1.0.0"))
public class OktaApplication {
    private static final Logger LOG = LoggerFactory.getLogger(OktaApplication.class);
    private static final String DEFAULT_ADDRESS = "0.0.0.0:3100";

    public static void main(String[] arguments) {
        try {
            run(arguments, System.getenv());
        } catch (OktaSettings.StartupException failure) {
            LOG.atError().addKeyValue("error", failure.getMessage()).log("mini-java-api-okta failed");
            System.exit(1);
        }
    }

    static ConfigurableApplicationContext run(String[] arguments, Map<String, String> environment) {
        OktaWiring wiring = OktaWiring.create(environment);
        String address = environment.getOrDefault("MINI_OKTA_API_ADDR", DEFAULT_ADDRESS);
        int colon = address.lastIndexOf(':');
        SpringApplication application = new SpringApplication(OktaApplication.class);
        application.setDefaultProperties(Map.of(
                "server.address", address.substring(0, colon),
                "server.port", address.substring(colon + 1)));
        application.addInitializers(context -> wiring.register((GenericApplicationContext) context));
        return application.run(arguments);
    }
}
