package com.bilet.notification.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.mail")
record MailProperties(@DefaultValue("noreply@bilet.local") String from) {}
