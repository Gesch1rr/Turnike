package com.bilet.common.api;

import java.util.function.Supplier;

public interface RetryingTransaction {
    <T> T run(ErrorCode exhausted, Supplier<T> work);
}
