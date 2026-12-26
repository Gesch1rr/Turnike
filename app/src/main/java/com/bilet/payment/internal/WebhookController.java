package com.bilet.payment.internal;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/psp/webhooks")
class WebhookController {

    private final WebhookService webhookService;

    WebhookController(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @PostMapping
    ResponseEntity<Void> receive(
            @RequestHeader(value = "Psp-Signature", required = false) String signature,
            @RequestBody(required = false) byte[] rawBody) {
        webhookService.handleWebhook(signature, rawBody);
        return ResponseEntity.ok().build();
    }
}
