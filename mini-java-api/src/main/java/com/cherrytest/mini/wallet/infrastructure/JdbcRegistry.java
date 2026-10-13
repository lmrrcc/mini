package com.cherrytest.mini.wallet.infrastructure;

import com.cherrytest.mini.wallet.domain.TokenBalance;
import com.cherrytest.mini.wallet.domain.Wallet;
import com.cherrytest.mini.wallet.domain.WalletError;
import com.cherrytest.mini.wallet.domain.WalletException;
import com.cherrytest.mini.wallet.domain.WalletPorts;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

final class JdbcRegistry implements WalletPorts.Registry {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcRegistry.class);
    private final JdbcClient jdbc;

    JdbcRegistry(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void initSchema() {
        jdbc.sql("CREATE TABLE IF NOT EXISTS registered_bitcoin_address (address TEXT PRIMARY KEY, owner_email TEXT NOT NULL)")
                .update();
        jdbc.sql("CREATE TABLE IF NOT EXISTS token_balance (address TEXT NOT NULL, token_id TEXT NOT NULL, "
                        + "token_name TEXT, token_amount BIGINT NOT NULL, PRIMARY KEY (address, token_id))")
                .update();
    }

    private static <T> T storage(String operation, String owner, Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException error) {
            LOG.atError().addKeyValue("error", error.getMessage()).addKeyValue("owner", owner).log(operation);
            throw new WalletException(WalletError.STORAGE_UNAVAILABLE);
        }
    }

    @Override
    public Optional<String> ownerOf(String address) {
        return storage("failed to lookup registered address", address, () -> jdbc.sql(
                        "SELECT owner_email FROM registered_bitcoin_address WHERE address = ?")
                .param(address)
                .query(String.class)
                .optional());
    }

    @Override
    public void register(String address, String ownerEmail) {
        storage("failed to register bitcoin address", Wallet.ownerLogId(ownerEmail), () -> jdbc.sql(
                        "INSERT INTO registered_bitcoin_address (address, owner_email) VALUES (?, ?)")
                .param(address)
                .param(ownerEmail)
                .update());
    }

    @Override
    public List<String> addressesOf(String ownerEmail) {
        return storage("failed to list registered addresses", Wallet.ownerLogId(ownerEmail), () -> jdbc.sql(
                        "SELECT address FROM registered_bitcoin_address WHERE owner_email = ? ORDER BY address")
                .param(ownerEmail)
                .query(String.class)
                .list());
    }

    @Override
    public List<TokenBalance> tokenBalances(String address) {
        return storage("failed to load token balances", address, () -> jdbc.sql(
                        "SELECT token_id, token_name, token_amount FROM token_balance WHERE address = ? ORDER BY token_id")
                .param(address)
                .query((row, index) -> new TokenBalance(row.getString(1), row.getString(2), row.getLong(3)))
                .list());
    }
}
