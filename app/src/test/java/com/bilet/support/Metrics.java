package com.bilet.support;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class Metrics {

    private final MeterRegistry registry;
    private final Map<Meter.Id, Double> baselines = new ConcurrentHashMap<>();

    public Metrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void reset() {
        baselines.clear();
        for (Meter meter : registry.getMeters()) {
            if (meter instanceof Counter counter) {
                baselines.put(meter.getId(), counter.count());
            }
        }
    }

    public double delta(String name, String... tags) {
        double sum = 0.0;
        for (Counter counter : findCounters(name, tags)) {
            double base = baselines.getOrDefault(counter.getId(), 0.0);
            sum += counter.count() - base;
        }
        return sum;
    }

    public double count(String name, String... tags) {
        double sum = 0.0;
        for (Counter counter : findCounters(name, tags)) {
            sum += counter.count();
        }
        return sum;
    }

    public double gauge(String name, String... tags) {
        Gauge gauge = registry.find(name).tags(tags).gauge();
        return gauge != null ? gauge.value() : 0.0;
    }

    private List<Counter> findCounters(String name, String... tags) {
        if (tags.length == 0) {
            return List.copyOf(registry.find(name).counters());
        }
        List<Tag> tagList = toTags(tags);
        return List.copyOf(registry.find(name).tags(tagList).counters());
    }

    private static List<Tag> toTags(String[] tags) {
        if (tags.length % 2 != 0) {
            throw new IllegalArgumentException("Tags must be key/value pairs: " + Arrays.toString(tags));
        }
        Tag[] result = new Tag[tags.length / 2];
        for (int i = 0; i < tags.length; i += 2) {
            result[i / 2] = Tag.of(tags[i], tags[i + 1]);
        }
        return Arrays.asList(result);
    }
}
