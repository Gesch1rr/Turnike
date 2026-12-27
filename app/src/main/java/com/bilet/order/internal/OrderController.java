package com.bilet.order.internal;

import com.bilet.common.api.CurrentUser;
import com.bilet.order.internal.OrderDtos.CancelOrderRequest;
import com.bilet.order.internal.OrderDtos.CancelOrderResponse;
import com.bilet.order.internal.OrderDtos.CreateOrderRequest;
import com.bilet.order.internal.OrderDtos.OrderPageResponse;
import com.bilet.order.internal.OrderDtos.OrderResponse;
import com.bilet.order.internal.OrderDtos.OrderTicketsResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class OrderController {

    private final OrderService orderService;

    OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping("/orders")
    @ApiResponse(responseCode = "201", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    ResponseEntity<OrderResponse> createOrder(@RequestBody CreateOrderRequest request, CurrentUser currentUser) {
        OrderService.CreateOrderResult result = orderService.createOrder(currentUser.id(), request);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result.response());
    }

    @GetMapping("/orders")
    OrderPageResponse listOrders(
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit,
            CurrentUser currentUser
    ) {
        return orderService.listOrders(currentUser.id(), cursor, limit);
    }

    @GetMapping("/orders/{id}")
    OrderResponse getOrder(@PathVariable("id") UUID orderId, CurrentUser currentUser) {
        return orderService.getOrder(currentUser.id(), orderId);
    }

    @PostMapping("/orders/{id}/cancel")
    CancelOrderResponse cancelOrder(
            @PathVariable("id") UUID orderId,
            @RequestBody CancelOrderRequest request,
            CurrentUser currentUser
    ) {
        return orderService.cancelOrder(currentUser.id(), orderId, request);
    }

    @GetMapping("/orders/{id}/tickets")
    OrderTicketsResponse getOrderTickets(@PathVariable("id") UUID orderId, CurrentUser currentUser) {
        return orderService.getOrderTickets(currentUser.id(), orderId);
    }
}
