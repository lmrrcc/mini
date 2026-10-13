package mini.prices;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Application {
    public static void main(String[] arguments) {
        SpringApplication application = new SpringApplication(Application.class);
        application.setDefaultProperties(Map.of("server.port", System.getenv().getOrDefault("PORT", "3001")));
        application.run(arguments);
    }

    @Bean(destroyMethod = "close")
    HikariDataSource pool() {
        return Database.pool(Environment.required("DATABASE_URL"));
    }

    @Bean
    Prices prices(HikariDataSource pool) {
        return new Prices(pool, Environment.required("BINANCE_API_BASE"));
    }
}
