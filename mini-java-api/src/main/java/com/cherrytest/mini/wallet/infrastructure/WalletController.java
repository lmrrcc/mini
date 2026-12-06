package com.cherrytest.mini.wallet.infrastructure;

import com.cherrytest.mini.wallet.application.WalletService;
import com.cherrytest.mini.wallet.domain.AddressValue;
import com.cherrytest.mini.wallet.domain.PortfolioTotal;
import com.cherrytest.mini.wallet.domain.TokenBalance;
import com.cherrytest.mini.wallet.domain.Wallet;
import com.cherrytest.mini.wallet.domain.WalletException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WalletController {
    private final WalletService wallet;
    private final JwtVerifier jwt;

    WalletController(WalletService wallet, JwtVerifier jwt) {
        this.wallet = wallet;
        this.jwt = jwt;
    }

    record Health(String status) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TokenBalanceResponse(
            @JsonProperty("token_id") String tokenId,
            @JsonProperty("token_name") @Nullable String tokenName,
            @JsonProperty("token_amount") long tokenAmount) {
        static TokenBalanceResponse from(TokenBalance balance) {
            return new TokenBalanceResponse(balance.tokenId(), balance.tokenName(), balance.tokenAmount());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AddressValueResponse(
            String address,
            @JsonProperty("address_amount") long addressAmount,
            double usdt,
            @Nullable List<TokenBalanceResponse> token) {
        static AddressValueResponse from(AddressValue value) {
            List<TokenBalance> tokens = value.token();
            return new AddressValueResponse(
                    value.address(),
                    value.addressAmount(),
                    value.usdt(),
                    tokens == null ? null : tokens.stream().map(TokenBalanceResponse::from).toList());
        }
    }

    record RegisterAddressRequest(@JsonProperty(required = true) String address) {}

    record RegisterAddressResponse(String address) {}

    record AddressListResponse(List<String> addresses) {}

    record PortfolioTotalResponse(
            @JsonProperty("address_count") long addressCount,
            @JsonProperty("address_amount") long addressAmount,
            double usdt) {
        static PortfolioTotalResponse from(PortfolioTotal total) {
            return new PortfolioTotalResponse(total.addressCount(), total.addressAmount(), total.usdt());
        }
    }

    record ErrorBody(String error) {}

    @GetMapping("/health")
    Health health() {
        return new Health("ok");
    }

    @GetMapping("/bitcoin/address/{address}")
    AddressValueResponse bitcoinAddress(
            @PathVariable String address, @RequestParam(required = false) @Nullable Long timestamp) {
        return AddressValueResponse.from(
                wallet.addressValue(address, timestamp == null ? Wallet.DEFAULT_TIMESTAMP : timestamp));
    }

    @PostMapping("/bitcoin/addresses")
    ResponseEntity<?> registerAddress(
            @RequestHeader(name = "Authorization", required = false) @Nullable String authorization,
            @RequestBody RegisterAddressRequest body) {
        Optional<String> email = jwt.email(authorization);
        if (email.isEmpty()) {
            return unauthorized();
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new RegisterAddressResponse(wallet.register(body.address(), email.get())));
    }

    @GetMapping("/bitcoin/addresses")
    ResponseEntity<?> listAddresses(
            @RequestHeader(name = "Authorization", required = false) @Nullable String authorization) {
        Optional<String> email = jwt.email(authorization);
        if (email.isEmpty()) {
            return unauthorized();
        }
        return ResponseEntity.ok(new AddressListResponse(wallet.addresses(email.get())));
    }

    @GetMapping("/bitcoin/addresses/total")
    ResponseEntity<?> portfolioTotal(
            @RequestHeader(name = "Authorization", required = false) @Nullable String authorization,
            @RequestParam(required = false) @Nullable Long timestamp) {
        Optional<String> email = jwt.email(authorization);
        if (email.isEmpty()) {
            return unauthorized();
        }
        return ResponseEntity.ok(PortfolioTotalResponse.from(
                wallet.portfolioTotal(email.get(), timestamp == null ? Wallet.DEFAULT_TIMESTAMP : timestamp)));
    }

    private static ResponseEntity<Map<String, String>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorized"));
    }

    @ExceptionHandler(WalletException.class)
    ResponseEntity<ErrorBody> walletError(WalletException exception) {
        HttpStatus status = switch (exception.error()) {
            case MCAP_UNAVAILABLE, BLOCKCHAIN_UNAVAILABLE, INVALID_RATE -> HttpStatus.BAD_GATEWAY;
            case INVALID_ADDRESS, INVALID_TIMESTAMP -> HttpStatus.BAD_REQUEST;
            case ADDRESS_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case STORAGE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case CONFLICT -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(new ErrorBody(exception.error().message()));
    }
}
