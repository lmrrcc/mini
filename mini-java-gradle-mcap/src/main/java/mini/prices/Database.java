package mini.prices;

import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.util.List;

final class Database {
    private static final int DEFAULT_PORT = 5432;
    private static final int MAXIMUM_POOL_SIZE = 5;

    private Database() {}

    static HikariDataSource pool(String databaseUrl) {
        URI uri = URI.create(databaseUrl);
        if (!List.of("postgres", "postgresql").contains(uri.getScheme())) {
            throw new IllegalArgumentException("invalid DATABASE_URL");
        }
        HikariDataSource source = new HikariDataSource();
        source.setJdbcUrl("jdbc:postgresql://" + uri.getHost() + ":" + (uri.getPort() < 0 ? DEFAULT_PORT : uri.getPort())
                + uri.getPath() + (uri.getQuery() == null ? "" : "?" + uri.getQuery()));
        String userInfo = uri.getUserInfo();
        if (userInfo != null) {
            String[] credentials = userInfo.split(":", 2);
            source.setUsername(credentials[0]);
            if (credentials.length > 1) {
                source.setPassword(credentials[1]);
            }
        }
        source.setMaximumPoolSize(MAXIMUM_POOL_SIZE);
        return source;
    }
}
