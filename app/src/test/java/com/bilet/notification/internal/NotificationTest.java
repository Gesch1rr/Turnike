package com.bilet.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.bilet.catalog.api.EventStatus;
import com.bilet.catalog.api.EventView;
import com.bilet.order.api.OrderStatus;
import com.bilet.order.api.OrderView;
import com.bilet.order.api.RefundReason;
import com.bilet.payment.api.PaymentRefunded;
import com.bilet.ticketing.api.TicketStatus;
import com.bilet.ticketing.api.TicketView;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class NotificationTest {

    @Test
    void NOT_04_html_kacisi_ve_turkce_karakter() throws Exception {
        JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
        EmailMessageBuilder builder = new EmailMessageBuilder(mailSender, new MailProperties("noreply@bilet.local"));
        Instant now = Instant.parse("2027-06-01T18:00:00Z");
        UUID orderId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        OrderView order = new OrderView(orderId, UUID.randomUUID(), eventId, OrderStatus.PAID, 20_000L, now, UUID.randomUUID());

        String dangerousName = "<script>alert(1)</script> \u00c7\u0131\u011f & \u015e\u00f6len";
        EventView event = new EventView(eventId, dangerousName, "Salon <b>1</b>", now, 6, EventStatus.PUBLISHED);
        List<TicketView> tickets = List.of(
                new TicketView("ABCDEFGHIJKLMNOPQRSTUVWXYZ", "A / 1 / 1", TicketStatus.VALID, null));

        MimeMessage raw = builder.buildTicketEmail("u1@test.local", order, event, tickets);
        MimeMessage parsed = roundTrip(raw);

        String body = parsed.getContent().toString();
        assertThat(body).contains("&lt;script&gt;");
        assertThat(body).contains("\u00c7\u0131\u011f &amp; \u015e\u00f6len");
        assertThat(body).doesNotContain("<script>");
        assertThat(parsed.getContentType().toLowerCase(java.util.Locale.ROOT)).contains("utf-8");
        assertThat(parsed.getSubject()).contains(dangerousName);

        EventView headerInjectionEvent = new EventView(
                eventId, "Konser\r\nBcc: baska@x.com", "Ana Salon", now, 6, EventStatus.PUBLISHED);
        MimeMessage injectedParsed = roundTrip(
                builder.buildTicketEmail("u1@test.local", order, headerInjectionEvent, tickets));

        assertThat(injectedParsed.getHeader("Bcc")).isNull();
        assertThat(injectedParsed.getRecipients(Message.RecipientType.BCC)).isNull();

        PaymentRefunded refund = new PaymentRefunded(orderId, UUID.randomUUID(), 20_000L, RefundReason.USER_CANCELLED);
        MimeMessage refundParsed = roundTrip(builder.buildRefundEmail("u1@test.local", order, event, refund));
        String refundBody = refundParsed.getContent().toString();
        assertThat(refundBody).contains("200,00 TL");
        assertThat(refundBody).contains("&lt;script&gt;");
        assertThat(refundBody).doesNotContain("<script>");
    }

    private static MimeMessage roundTrip(MimeMessage message) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        message.writeTo(out);
        Session session = Session.getInstance(new Properties());
        return new MimeMessage(session, new ByteArrayInputStream(out.toByteArray()));
    }
}
