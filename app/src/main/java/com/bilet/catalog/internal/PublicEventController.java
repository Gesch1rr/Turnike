package com.bilet.catalog.internal;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/events")
class PublicEventController {

    private final EventQueryService queries;

    PublicEventController(EventQueryService queries) {
        this.queries = queries;
    }

    @GetMapping
    EventQueryService.PublicEventPageResponse list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit
    ) {
        return queries.listPublic(cursor, limit);
    }

    @GetMapping("/{id}")
    EventQueryService.EventDetailResponse get(@PathVariable UUID id) {
        return queries.getPublic(id);
    }
}
