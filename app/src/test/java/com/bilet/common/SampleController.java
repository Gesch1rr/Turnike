package com.bilet.common;

import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SampleController {

    private static final Instant FIXED_INSTANT = Instant.parse("2027-06-01T18:00:00Z");

    private final JdbcClient jdbc;
    private final RetryingTransaction retryingTransaction;

    SampleController(JdbcClient jdbc, RetryingTransaction retryingTransaction) {
        this.jdbc = jdbc;
        this.retryingTransaction = retryingTransaction;
    }

    @GetMapping("/test/instant")
    InstantResponse instant() {
        return new InstantResponse(FIXED_INSTANT);
    }

    @GetMapping("/test/db")
    Map<String, Integer> db() {
        Integer one = jdbc.sql("SELECT 1").query(Integer.class).single();
        return Map.of("ok", one);
    }

    @PostMapping("/test/echo")
    EchoRequest echo(@Valid @RequestBody EchoRequest request) {
        return request;
    }

    @PostMapping("/test/two-rows")
    Map<String, Integer> twoRows(@Valid @RequestBody TwoRowsRequest request) {
        int updated = retryingTransaction.run(ErrorCode.BUSY, () -> {
            int first = jdbc.sql("UPDATE event SET name = :name WHERE id = :id")
                    .param("name", request.name())
                    .param("id", request.firstId())
                    .update();
            int second = jdbc.sql("UPDATE event SET name = :name WHERE id = :id")
                    .param("name", request.name())
                    .param("id", request.secondId())
                    .update();
            return first + second;
        });
        return Map.of("updated", updated);
    }

    record InstantResponse(Instant instant) {}

    record EchoRequest(@NotNull UUID id, List<@NotNull Long> seatIds, String password) {}

    record TwoRowsRequest(@NotNull UUID firstId, @NotNull UUID secondId, @NotNull String name) {}
}
