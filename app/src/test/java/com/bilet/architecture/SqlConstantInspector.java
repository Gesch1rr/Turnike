package com.bilet.architecture;

import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SqlConstantInspector {

    private static final Pattern SQL_VERB = Pattern.compile(
            "(?i)\\b(SELECT|INSERT\\s+INTO|UPDATE|DELETE\\s+FROM|TRUNCATE\\s+TABLE)\\b");
    private static final Pattern FOR_UPDATE = Pattern.compile("(?i)\\bFOR\\s+UPDATE\\b");
    private static final Pattern TABLE_REF = Pattern.compile(
            "(?i)\\b(?:FROM|JOIN|INTO|UPDATE)\\s+(?:ONLY\\s+)?(?:public\\.)?([a-z_][a-z0-9_]*)\\b");

    static final Map<String, String> TABLE_OWNER = Map.ofEntries(
            Map.entry("outbox_event", "messaging"),
            Map.entry("processed_message", "messaging"),
            Map.entry("app_user", "identity"),
            Map.entry("refresh_token", "identity"),
            Map.entry("event", "catalog"),
            Map.entry("event_seat", "inventory"),
            Map.entry("seat_hold", "inventory"),
            Map.entry("ticket", "ticketing"),
            Map.entry("orders", "order"),
            Map.entry("order_item", "order"),
            Map.entry("payment_attempt", "payment"),
            Map.entry("refund", "payment"),
            Map.entry("psp_webhook", "payment")
    );

    private SqlConstantInspector() {}

    static List<String> stringConstants(JavaClass javaClass) {
        List<String> values = new ArrayList<>();
        javaClass.getSource().ifPresent(source -> {
            URI uri = source.getUri();
            try (InputStream in = uri.toURL().openStream()) {
                ClassModel model = ClassFile.of().parse(in.readAllBytes());
                for (PoolEntry entry : model.constantPool()) {
                    if (entry instanceof StringEntry se) {
                        values.add(se.stringValue());
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        for (JavaMethod method : javaClass.getMethods()) {
            for (JavaAnnotation<JavaMethod> annotation : method.getAnnotations()) {
                annotation.getProperties().values().forEach(v -> collectStrings(v, values));
            }
        }
        return values;
    }

    static boolean containsForUpdate(String text) {
        return text != null && FOR_UPDATE.matcher(text).find();
    }

    static Set<String> referencedTables(String text) {
        if (text == null || !SQL_VERB.matcher(text).find()) {
            return Set.of();
        }
        Set<String> tables = new LinkedHashSet<>();
        Matcher matcher = TABLE_REF.matcher(text);
        while (matcher.find()) {
            String candidate = matcher.group(1).toLowerCase(Locale.ROOT);
            if (TABLE_OWNER.containsKey(candidate)) {
                tables.add(candidate);
            }
        }
        return tables;
    }

    private static void collectStrings(Object value, List<String> out) {
        if (value instanceof String s) {
            out.add(s);
        } else if (value instanceof Object[] arr) {
            for (Object item : arr) {
                collectStrings(item, out);
            }
        }
    }
}
