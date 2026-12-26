package com.bilet.e2e;

import com.bilet.support.ApiClient;
import com.bilet.support.ApiClient.ApiResponse;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

record BalancedApi(List<ApiClient> instances) {

    private static final AtomicInteger TURN = new AtomicInteger();

    BalancedApi withToken(String token) {
        return new BalancedApi(instances.stream().map(instance -> instance.withToken(token)).toList());
    }

    BalancedApi withHeader(String name, String value) {
        return new BalancedApi(instances.stream().map(instance -> instance.withHeader(name, value)).toList());
    }

    ApiResponse get(String path) {
        return next().get(path);
    }

    ApiResponse post(String path, Object body) {
        return next().post(path, body);
    }

    ApiClient next() {
        return instances.get(Math.floorMod(TURN.getAndIncrement(), instances.size()));
    }
}
