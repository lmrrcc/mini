package com.cherrytest.mini.wallet.infrastructure;

import com.cherrytest.mini.wallet.domain.WalletError;
import com.cherrytest.mini.wallet.domain.WalletException;
import com.cherrytest.mini.wallet.domain.WalletPorts;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class HttpUpstreams implements WalletPorts.PriceFeed, WalletPorts.Blockchain {
    private static final Logger LOG = LoggerFactory.getLogger(HttpUpstreams.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final HttpClient client;
    private final String mcapUrl;
    private final String blockchainApiBase;

    HttpUpstreams(HttpClient client, String mcapUrl, String blockchainApiBase) {
        this.client = client;
        this.mcapUrl = mcapUrl;
        this.blockchainApiBase = blockchainApiBase;
    }

    private HttpResponse<String> get(String url, WalletError failure) {
        try {
            return client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            LOG.atError().addKeyValue("error", exception.getMessage()).addKeyValue("url", url).log("upstream request failed");
            throw new WalletException(failure);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new WalletException(failure);
        }
    }

    @Override
    public long btcUsdt(long timestamp) {
        HttpResponse<String> response = get(mcapUrl + "/btc/usdt?timestamp=" + timestamp, WalletError.MCAP_UNAVAILABLE);
        if (response.statusCode() < 200 || response.statusCode() > 299) {
            LOG.atError().addKeyValue("status", response.statusCode()).addKeyValue("timestamp", timestamp)
                    .log("mcap request rejected");
            throw new WalletException(WalletError.MCAP_UNAVAILABLE);
        }
        long rate = unsigned(response.body(), "btc_usdt", WalletError.MCAP_UNAVAILABLE);
        if (rate == 0) {
            LOG.atError().addKeyValue("timestamp", timestamp).log("mcap returned zero btc usdt rate");
            throw new WalletException(WalletError.INVALID_RATE);
        }
        return rate;
    }

    @Override
    public long addressAmountSats(String address) {
        String trimmed = address.strip();
        HttpResponse<String> response =
                get(blockchainApiBase + "/address/" + trimmed, WalletError.BLOCKCHAIN_UNAVAILABLE);
        if (response.statusCode() == 404) {
            throw new WalletException(WalletError.ADDRESS_NOT_FOUND);
        }
        if (response.statusCode() < 200 || response.statusCode() > 299) {
            LOG.atError().addKeyValue("status", response.statusCode()).log("blockchain balance request rejected");
            throw new WalletException(WalletError.BLOCKCHAIN_UNAVAILABLE);
        }
        JsonNode stats = parse(response.body(), WalletError.BLOCKCHAIN_UNAVAILABLE).path("chain_stats");
        long funded = number(stats.get("funded_txo_sum"), WalletError.BLOCKCHAIN_UNAVAILABLE);
        long spent = number(stats.get("spent_txo_sum"), WalletError.BLOCKCHAIN_UNAVAILABLE);
        long balance = Long.compareUnsigned(funded, spent) > 0 ? funded - spent : 0;
        if (balance == 0) {
            throw new WalletException(WalletError.ADDRESS_NOT_FOUND);
        }
        return balance;
    }

    private static JsonNode parse(String body, WalletError failure) {
        try {
            return JSON.readTree(body);
        } catch (JacksonException exception) {
            throw new WalletException(failure);
        }
    }

    private static long unsigned(String body, String field, WalletError failure) {
        return number(parse(body, failure).get(field), failure);
    }

    private static long number(@Nullable JsonNode node, WalletError failure) {
        if (node == null || !node.isIntegralNumber() || node.asLong() < 0) {
            throw new WalletException(failure);
        }
        return node.asLong();
    }
}
