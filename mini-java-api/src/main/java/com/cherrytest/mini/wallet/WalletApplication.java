package com.cherrytest.mini.wallet;

import com.cherrytest.mini.wallet.infrastructure.Settings;
import com.cherrytest.mini.wallet.infrastructure.WalletWiring;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@OpenAPIDefinition(info = @Info(title = "mini-java-api", version = "1.0.0"))
public class WalletApplication {
    private static final Logger LOG = LoggerFactory.getLogger(WalletApplication.class);

    public static void main(String[] arguments) {
        try {
            run(arguments, System.getenv());
        } catch (Settings.StartupException failure) {
            LOG.atError().addKeyValue("error", failure.getMessage()).log("mini-java-api failed");
            System.exit(1);
        }
    }

    static ConfigurableApplicationContext run(String[] arguments, Map<String, String> environment) {
        Settings settings = Settings.from(environment);
        WalletWiring wiring = WalletWiring.create(settings);
        int colon = settings.address().lastIndexOf(':');
        SpringApplication application = new SpringApplication(WalletApplication.class);
        application.setDefaultProperties(Map.of(
                "server.address", settings.address().substring(0, colon),
                "server.port", settings.address().substring(colon + 1)));
        application.addInitializers(context -> wiring.register((GenericApplicationContext) context));
        return application.run(arguments);
    }
}
