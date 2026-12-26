package com.bilet.inventory.internal;

import com.bilet.common.api.CurrentUser;
import com.bilet.inventory.internal.InventoryDtos.CreateHoldRequest;
import com.bilet.inventory.internal.InventoryDtos.HoldResponse;
import com.bilet.inventory.internal.InventoryDtos.SeatPlanRequest;
import com.bilet.inventory.internal.InventoryDtos.SeatPlanResponse;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class InventoryController {

    private final SeatPlanService seatPlanService;
    private final SeatMapService seatMapService;
    private final HoldService holdService;

    InventoryController(SeatPlanService seatPlanService, SeatMapService seatMapService, HoldService holdService) {
        this.seatPlanService = seatPlanService;
        this.seatMapService = seatMapService;
        this.holdService = holdService;
    }

    @PostMapping("/admin/events/{id}/seats")
    @ResponseStatus(HttpStatus.CREATED)
    SeatPlanResponse uploadSeatPlan(@PathVariable("id") UUID eventId, @RequestBody SeatPlanRequest request) {
        return seatPlanService.uploadPlan(eventId, request);
    }

    @GetMapping(path = "/events/{id}/seats", produces = MediaType.APPLICATION_JSON_VALUE)
    byte[] getSeatMap(@PathVariable("id") UUID eventId) {
        return seatMapService.getSeatMapJson(eventId);
    }

    @PostMapping("/events/{id}/holds")
    ResponseEntity<HoldResponse> createHold(
            @PathVariable("id") UUID eventId,
            @RequestBody CreateHoldRequest request,
            CurrentUser currentUser
    ) {
        HoldService.CreateHoldResult result = holdService.createHold(currentUser.id(), eventId, request);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result.response());
    }

    @GetMapping("/holds/{id}")
    HoldResponse getHold(@PathVariable("id") UUID holdId, CurrentUser currentUser) {
        return holdService.getHold(currentUser.id(), holdId);
    }

    @DeleteMapping("/holds/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void releaseHold(@PathVariable("id") UUID holdId, CurrentUser currentUser) {
        holdService.releaseHold(currentUser.id(), holdId);
    }
}
