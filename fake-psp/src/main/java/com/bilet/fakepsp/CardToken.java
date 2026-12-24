package com.bilet.fakepsp;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.http.HttpStatus;

enum CardToken {
    TOK_OK("tok_ok"),
    TOK_DECLINED("tok_declined"),
    TOK_ASYNC_OK("tok_async_ok"),
    TOK_TIMEOUT_OK("tok_timeout_ok"),
    TOK_TIMEOUT_LOST("tok_timeout_lost"),
    TOK_NO_WEBHOOK("tok_no_webhook"),
    TOK_DUP_WEBHOOK("tok_dup_webhook"),
    TOK_OUT_OF_ORDER("tok_out_of_order"),
    TOK_LATE_OK("tok_late_ok"),
    TOK_WRONG_AMOUNT("tok_wrong_amount"),
    TOK_REFUND_FLAKY("tok_refund_flaky"),
    TOK_REFUND_DEAD("tok_refund_dead");

    private static final Map<String, CardToken> BY_VALUE = Stream.of(values())
            .collect(Collectors.toUnmodifiableMap(CardToken::value, Function.identity()));

    private final String value;

    CardToken(String value) {
        this.value = value;
    }

    String value() {
        return value;
    }

    static CardToken fromValue(String raw) {
        CardToken token = raw == null ? null : BY_VALUE.get(raw);
        if (token == null) {
            throw new PspException(HttpStatus.BAD_REQUEST, "Unknown card token");
        }
        return token;
    }
}
