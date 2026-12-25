package com.bilet.ticketing.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.SeatConflictException;
import com.bilet.ticketing.api.TicketLine;
import com.bilet.ticketing.api.TicketStatus;
import com.bilet.ticketing.api.TicketView;
import com.bilet.ticketing.api.TicketingApi;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class TicketingApiImpl implements TicketingApi {

    private static final int MAX_CODE_ATTEMPTS = 5;

    private final TicketRepository ticketRepository;
    private final TicketCodeGenerator codeGenerator;

    TicketingApiImpl(TicketRepository ticketRepository, TicketCodeGenerator codeGenerator) {
        this.ticketRepository = ticketRepository;
        this.codeGenerator = codeGenerator;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void issue(UUID orderId, UUID eventId, List<TicketLine> lines, Instant now) {
        for (TicketLine line : lines) {
            issueOne(orderId, eventId, line, now);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void voidForUser(UUID orderId, Instant now) {
        List<TicketRepository.LockedTicket> tickets = ticketRepository.lockByOrder(orderId);
        for (TicketRepository.LockedTicket ticket : tickets) {
            if (ticket.status() == TicketStatus.USED) {
                throw new ApiException(ErrorCode.TICKET_ALREADY_USED, Map.of("usedAt", ticket.usedAt()));
            }
        }
        ticketRepository.voidValidByOrder(orderId, now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void voidForEvent(UUID orderId, Instant now) {
        ticketRepository.voidLiveByOrder(orderId, now);
    }

    @Override
    public List<TicketView> findByOrder(UUID orderId) {
        return ticketRepository.findByOrder(orderId);
    }

    private void issueOne(UUID orderId, UUID eventId, TicketLine line, Instant now) {
        for (int attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
            String code = codeGenerator.generate();
            try {
                if (ticketRepository.insertIfCodeUnique(orderId, eventId, line, code, now)) {
                    return;
                }
            } catch (DuplicateKeyException ex) {
                throw new SeatConflictException("Live ticket conflict for seat " + line.seatId());
            }
        }
        throw new IllegalStateException("Could not allocate unique ticket code for order " + orderId);
    }
}
