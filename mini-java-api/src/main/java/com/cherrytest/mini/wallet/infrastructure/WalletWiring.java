package com.cherrytest.mini.wallet.infrastructure;

import com.cherrytest.mini.wallet.application.WalletService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class WalletWiring {
    private static final int MAXIMUM_POOL_CONNECTIONS = 5;
    private final Settings settings;
    private final WalletService service;
    private final JwtVerifier verifier;

    private WalletWiring(Settings settings, WalletService service, JwtVerifier verifier) {
        this.settings = settings;
        this.service = service;
        this.verifier = verifier;
    }

    public static WalletWiring create(Settings settings) {
        HttpClient http = HttpClient.newHttpClient();
        JwtVerifier verifier = JwtVerifier.load(http, settings, Clock.systemUTC());
        HikariDataSource pool = pool(settings.databaseUrl());
        JdbcRegistry registry = new JdbcRegistry(JdbcClient.create(pool));
        try {
            registry.initSchema();
        } catch (RuntimeException failure) {
            pool.close();
            throw new Settings.StartupException("failed to create registered_bitcoin_address table: " + failure.getMessage());
        }
        HttpUpstreams upstreams = new HttpUpstreams(http, settings.mcapUrl(), settings.blockchainApiBase());
        return new WalletWiring(settings, new WalletService(upstreams, upstreams, registry), verifier);
    }

    static HikariDataSource pool(String databaseUrl) {
        URI uri;
        try {
            uri = new URI(databaseUrl);
        } catch (URISyntaxException exception) {
            throw new Settings.StartupException("database connection failed: " + exception.getMessage());
        }
        String userInfo = uri.getRawUserInfo() == null ? "" : uri.getRawUserInfo();
        int colon = userInfo.indexOf(':');
        HikariConfig config = new HikariConfig();
        String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
        config.setJdbcUrl("jdbc:postgresql://" + uri.getHost() + ":" + (uri.getPort() < 0 ? 5432 : uri.getPort())
                + uri.getRawPath() + query);
        config.setUsername(URLDecoder.decode(colon < 0 ? userInfo : userInfo.substring(0, colon), StandardCharsets.UTF_8));
        config.setPassword(colon < 0 ? "" : URLDecoder.decode(userInfo.substring(colon + 1), StandardCharsets.UTF_8));
        config.setMaximumPoolSize(MAXIMUM_POOL_CONNECTIONS);
        try {
            return new HikariDataSource(config);
        } catch (RuntimeException failure) {
            throw new Settings.StartupException("database connection failed: " + failure.getMessage());
        }
    }

    public void register(GenericApplicationContext context) {
        context.registerBean(WalletService.class, () -> service);
        context.registerBean(JwtVerifier.class, () -> verifier);
        context.registerBean("securityHeaders", FilterRegistrationBean.class, () -> {
            FilterRegistrationBean<SecurityHeaders> registration =
                    new FilterRegistrationBean<>(new SecurityHeaders(settings.https()));
            registration.setOrder(0);
            return registration;
        });
    }
}
