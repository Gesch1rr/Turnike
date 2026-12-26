package com.bilet.e2e;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import tools.jackson.databind.JsonNode;

final class Mailbox {

    private static final String TICKET_SUBJECT = "Biletleriniz";
    private static final String REFUND_SUBJECT = "İade Onayı";

    private final String url;

    Mailbox(String url) {
        this.url = url;
    }

    List<String> ticketMails(Customer customer) {
        return bodiesOf(customer, TICKET_SUBJECT);
    }

    List<String> refundMails(Customer customer) {
        return bodiesOf(customer, REFUND_SUBJECT);
    }

    private List<String> bodiesOf(Customer customer, String subjectPrefix) {
        String query = URLEncoder.encode("to:\"" + customer.email() + "\"", StandardCharsets.UTF_8);
        JsonNode found = JsonHttp.get(url + "/api/v1/search?query=" + query);
        return found.get("messages").valueStream()
                .filter(message -> message.get("Subject").asString().startsWith(subjectPrefix))
                .map(message -> JsonHttp.get(url + "/api/v1/message/" + message.get("ID").asString()))
                .map(message -> message.get("HTML").asString())
                .toList();
    }
}
