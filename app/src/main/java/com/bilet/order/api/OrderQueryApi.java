package com.bilet.order.api;

import java.util.UUID;

public interface OrderQueryApi {
    OrderView get(UUID orderId);
}
