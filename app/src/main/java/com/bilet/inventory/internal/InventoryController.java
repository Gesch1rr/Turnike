package com.bilet.inventory.internal;

import com.bilet.common.api.CurrentUser;
import com.bilet.inventory.internal.InventoryDtos.CreateHoldRequest;
import com.bilet.inventory.internal.InventoryDtos.HoldResponse;
import com.bilet.inventory.internal.InventoryDtos.SeatMapResponse;
import com.bilet.inventory.internal.InventoryDtos.SeatPlanRequest;
import com.bilet.inventory.internal.InventoryDtos.SeatPlanResponse;
import com.bilet.inventory.internal.SeatMapService.SeatMapPayload;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1")
class InventoryController {

    private final SeatPlanService seatPlanService;
    private final SeatMapService seatMapService;
    private final SeatStreamService seatStreamService;
    private final HoldService holdService;

    InventoryController(SeatPlanService seatPlanService, SeatMapService seatMapService,
            SeatStreamService seatStreamService, HoldService holdService) {
        this.seatPlanService = seatPlanService;
        this.seatMapService = seatMapService;
        this.seatStreamService = seatStreamService;
        this.holdService = holdService;
    }

    @PostMapping("/admin/events/{id}/seats")
    @ResponseStatus(HttpStatus.CREATED)
    SeatPlanResponse uploadSeatPlan(@PathVariable("id") UUID eventId, @RequestBody SeatPlanRequest request) {
        return seatPlanService.uploadPlan(eventId, request);
    }

    @GetMapping(path = "/events/{id}/seats", produces = MediaType.APPLICATION_JSON_VALUE)
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SeatMapResponse.class)))
    @ApiResponse(responseCode = "304", content = @Content)
    ResponseEntity<byte[]> getSeatMap(
            @PathVariable("id") UUID eventId,
            @RequestHeader(name = HttpHeaders.ACCEPT_ENCODING, defaultValue = "") String acceptEncoding,
            @RequestHeader(name = HttpHeaders.IF_NONE_MATCH, defaultValue = "") String ifNoneMatch
    ) {
        SeatMapPayload map = seatMapService.getSeatMap(eventId);
        boolean anyVersion = ifNoneMatch.equals("*");
        ResponseEntity.BodyBuilder response = ResponseEntity.status(anyVersion ? HttpStatus.NOT_MODIFIED : HttpStatus.OK)
                .eTag(map.etag())
                .varyBy(HttpHeaders.ACCEPT_ENCODING)
                .cacheControl(CacheControl.noCache());
        if (anyVersion) {
            return response.build();
        }
        return acceptsGzip(acceptEncoding)
                ? response.header(HttpHeaders.CONTENT_ENCODING, "gzip").body(map.gzip())
                : response.body(map.json());
    }

    @GetMapping(path = "/events/{id}/seats/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = String.class)))
    ResponseEntity<SseEmitter> streamSeats(@PathVariable("id") UUID eventId) {
        SseEmitter emitter = seatStreamService.open(eventId);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .cacheControl(CacheControl.noCache())
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    static boolean acceptsGzip(String acceptEncoding) {
        return Arrays.stream(acceptEncoding.toLowerCase(Locale.ROOT).replaceAll("\\s", "").split(","))
                .anyMatch(e -> e.equals("gzip") || e.startsWith("gzip;q=") && !e.matches("gzip;q=0(\\.0*)?"));
    }

    @PostMapping("/events/{id}/holds")
    @ApiResponse(responseCode = "201", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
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
