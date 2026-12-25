package com.bilet.order.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.order.api.OrderQueryApi;
import com.bilet.order.api.OrderView;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class OrderQueryApiImpl implements OrderQueryApi {

    private final OrderRepository orderRepository;

    OrderQueryApiImpl(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Override
    public OrderView get(UUID orderId) {
        return orderRepository.findById(orderId)
                .map(OrderRepository.OrderRow::toView)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }
}
