package com.bilet.notification.internal;

import com.bilet.catalog.api.EventView;
import com.bilet.order.api.OrderView;
import com.bilet.payment.api.PaymentRefunded;
import com.bilet.ticketing.api.TicketView;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
class EmailMessageBuilder {

    private final JavaMailSender mailSender;
    private final MailProperties properties;

    EmailMessageBuilder(JavaMailSender mailSender, MailProperties properties) {
        this.mailSender = mailSender;
        this.properties = properties;
    }

    MimeMessage buildTicketEmail(String to, OrderView order, EventView event, List<TicketView> tickets) {
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html lang=\"tr\"><head><meta charset=\"UTF-8\"></head><body>");
        html.append("<h1>").append(escapeHtml(event.name())).append("</h1>");
        html.append("<p>Mekân: ").append(escapeHtml(event.venueName())).append("</p>");
        html.append("<p>Tarih: ").append(escapeHtml(event.startsAt().toString())).append("</p>");
        html.append("<p>Sipariş: ").append(escapeHtml(order.id().toString())).append("</p>");
        html.append("<p>Toplam: ").append(formatTry(order.totalMinor())).append("</p>");
        html.append("<ul>");
        for (TicketView ticket : tickets) {
            html.append("<li>")
                    .append(escapeHtml(ticket.seatLabel()))
                    .append(" - ")
                    .append(escapeHtml(ticket.code()))
                    .append("</li>");
        }
        html.append("</ul></body></html>");

        return createHtmlMessage(to, "Biletleriniz - " + event.name(), html.toString());
    }

    MimeMessage buildRefundEmail(String to, OrderView order, EventView event, PaymentRefunded refund) {
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html lang=\"tr\"><head><meta charset=\"UTF-8\"></head><body>");
        html.append("<h1>İade Bilgilendirmesi</h1>");
        html.append("<p>Etkinlik: ").append(escapeHtml(event.name())).append("</p>");
        html.append("<p>Sipariş: ").append(escapeHtml(order.id().toString())).append("</p>");
        html.append("<p>İade: ").append(escapeHtml(refund.refundId().toString())).append("</p>");
        html.append("<p>Tutar: ").append(formatTry(refund.amountMinor())).append("</p>");
        html.append("<p>Sebep: ").append(escapeHtml(refund.reason().name())).append("</p>");
        html.append("</body></html>");

        return createHtmlMessage(to, "İade Onayı - " + event.name(), html.toString());
    }

    private MimeMessage createHtmlMessage(String to, String subject, String html) {
        MimeMessage message = mailSender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(properties.from());
            helper.setTo(to);
            helper.setSubject(sanitizeHeader(subject));
            helper.setText(html, true);
            return message;
        } catch (MessagingException e) {
            throw new MailPreparationException("Failed to build email message", e);
        }
    }

    static String formatTry(long amountMinor) {
        long lira = amountMinor / 100L;
        long kurus = Math.abs(amountMinor % 100L);
        return String.format(Locale.ROOT, "%d,%02d TL", lira, kurus);
    }

    static String sanitizeHeader(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\r', ' ').replace('\n', ' ');
    }

    static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
