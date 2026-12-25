package com.bilet.ticketing.internal;

import com.bilet.ticketing.internal.CheckInService.CheckInRequest;
import com.bilet.ticketing.internal.CheckInService.CheckInResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class TicketController {

    private final CheckInService checkInService;

    TicketController(CheckInService checkInService) {
        this.checkInService = checkInService;
    }

    @PostMapping("/admin/tickets/check-in")
    CheckInResponse checkIn(@RequestBody CheckInRequest request) {
        return checkInService.checkIn(request);
    }
}
