package com.bilet.catalog.internal;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/events")
class AdminEventController {

    private final EventService events;
    private final EventQueryService queries;

    AdminEventController(EventService events, EventQueryService queries) {
        this.events = events;
        this.queries = queries;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    EventService.EventMutationResponse create(@RequestBody EventValidator.EventRequest request) {
        return events.create(request);
    }

    @PutMapping("/{id}")
    EventService.EventMutationResponse update(
            @PathVariable UUID id,
            @RequestBody EventValidator.EventRequest request
    ) {
        return events.update(id, request);
    }

    @GetMapping
    EventQueryService.AdminEventPageResponse list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit
    ) {
        return queries.listAdmin(cursor, limit);
    }

    @GetMapping("/{id}")
    EventQueryService.EventDetailResponse get(@PathVariable UUID id) {
        return queries.getAdmin(id);
    }

    @PostMapping("/{id}/publish")
    EventService.EventMutationResponse publish(@PathVariable UUID id) {
        return events.publish(id);
    }

    @PostMapping("/{id}/cancel")
    EventService.EventMutationResponse cancel(@PathVariable UUID id) {
        return events.cancel(id);
    }
}
