package com.bilet.support;

import java.util.Map;
import java.util.concurrent.*;

public final class RaceRunner {

    public interface Work { String run(int no) throws Exception; }

    public static Map<String, Integer> race(int n, Work work) throws InterruptedException {
        var ready = new CountDownLatch(n);
        var go = new CountDownLatch(1);
        var counts = new ConcurrentSkipListMap<String, Integer>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < n; i++) {
                int no = i;
                pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    String code;
                    try {
                        code = work.run(no);
                    } catch (Exception e) {
                        code = "!!" + e.getClass().getSimpleName();
                    }
                    return counts.merge(code, 1, Integer::sum);
                });
            }
            ready.await();
            go.countDown();
        }
        return counts;
    }
}
