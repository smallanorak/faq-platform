import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 开放接口压测。零依赖，签名逻辑直接复用 {@code examples/java-signature/FaqClient.java}，
 * 不重复实现一遍 HMAC——压测脚本自己算错签名，测出来的数字没有意义。
 *
 * <pre>
 * javac -d out examples/java-signature/FaqClient.java scripts/bench/Bench.java
 * java -cp out Bench --base http://127.0.0.1:8080 --app demo-app --secret demo-secret-please-change \
 *      --threads 8 --seconds 20 --question "怎么重置密码"
 * </pre>
 *
 * <p>只测 {@code /openapi/v1/qa/ask} 全链路（签名 → 防重放 → 限流 → 召回 → 组装 → 落库），
 * 不单测召回函数：用户感知的是接口延迟，不是某个方法的耗时。</p>
 */
public final class Bench {

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parse(args);
        String base = options.getOrDefault("--base", "http://127.0.0.1:8080");
        String app = options.getOrDefault("--app", "demo-app");
        String secret = options.getOrDefault("--secret", "demo-secret-please-change");
        int threads = Integer.parseInt(options.getOrDefault("--threads", "8"));
        int seconds = Integer.parseInt(options.getOrDefault("--seconds", "20"));
        String question = options.getOrDefault("--question", "怎么重置密码");

        FaqClient client = new FaqClient(base, app, secret, Duration.ofSeconds(3), 1, 0L);

        // 预热：让 JIT、连接池、服务端缓存都进入稳态，避免前几百毫秒的冷启动拉高分位数
        for (int i = 0; i < 20; i++) {
            try {
                client.ask(question);
            } catch (RuntimeException ignored) {
                // 预热失败不影响正式统计，正式阶段会单独记失败数
            }
        }

        AtomicLong ok = new AtomicLong();
        AtomicLong fail = new AtomicLong();
        long deadline = System.nanoTime() + seconds * 1_000_000_000L;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Recorder> recorders = new ArrayList<>();
        List<Future<?>> futures = new ArrayList<>();

        for (int t = 0; t < threads; t++) {
            Recorder recorder = new Recorder();
            recorders.add(recorder);
            futures.add(pool.submit(() -> {
                while (System.nanoTime() < deadline) {
                    long start = System.nanoTime();
                    try {
                        client.ask(question);
                        ok.incrementAndGet();
                    } catch (RuntimeException ex) {
                        fail.incrementAndGet();
                    }
                    recorder.add((System.nanoTime() - start) / 1000L);
                }
                return null;
            }));
        }
        for (Future<?> future : futures) {
            future.get();
        }
        pool.shutdown();

        long[] all = merge(recorders);
        java.util.Arrays.sort(all);
        long total = ok.get() + fail.get();

        System.out.println();
        System.out.println("== FAQ Platform 开放接口压测 ==");
        System.out.println("目标      " + base + "  (POST /openapi/v1/qa/ask)");
        System.out.println("并发      " + threads + " 线程 × " + seconds + " 秒");
        System.out.println("请求      " + total + "  成功 " + ok.get() + "  失败 " + fail.get());
        System.out.printf("吞吐      %.1f req/s%n", ok.get() / (double) seconds);
        System.out.printf("延迟      P50 %.1f ms · P95 %.1f ms · P99 %.1f ms · P999 %.1f ms · max %.1f ms%n",
                percentile(all, 50), percentile(all, 95), percentile(all, 99),
                percentile(all, 99.9), all.length == 0 ? 0 : all[all.length - 1] / 1000.0);
        System.out.println();
        System.out.println("堆占用请另取：curl -s http://127.0.0.1:8080/actuator/metrics/jvm.memory.used");
    }

    private static long[] merge(List<Recorder> recorders) {
        int size = recorders.stream().mapToInt(r -> r.size).sum();
        long[] all = new long[size];
        int position = 0;
        for (Recorder recorder : recorders) {
            System.arraycopy(recorder.data, 0, all, position, recorder.size);
            position += recorder.size;
        }
        return all;
    }

    private static double percentile(long[] sortedMicros, double percentile) {
        if (sortedMicros.length == 0) {
            return 0D;
        }
        int index = (int) Math.ceil(percentile / 100.0 * sortedMicros.length) - 1;
        index = Math.max(0, Math.min(sortedMicros.length - 1, index));
        return sortedMicros[index] / 1000.0;
    }

    private static Map<String, String> parse(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            options.put(args[i], i + 1 < args.length ? args[i + 1] : "");
        }
        return options;
    }

    /** 每线程独立缓冲，避免压测自己的锁竞争污染被测延迟。 */
    private static final class Recorder {
        private final long[] data = new long[1_000_000];
        private int size;

        void add(long micros) {
            if (size < data.length) {
                data[size++] = micros;
            }
        }
    }
}
