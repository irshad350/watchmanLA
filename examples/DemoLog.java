import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Writes a pretend Tomcat order API log, where some calls die part way.
 * Run: java examples/DemoLog.java demo.log   (writes an hour of history, then keeps going; Ctrl+C to stop)
 */
public class DemoLog {
    static final DateTimeFormatter F = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss,SSS");
    static final Random R = new Random();
    record Line(LocalDateTime at, String text) {}

    public static void main(String[] a) throws Exception {
        Path file = Path.of(a.length > 0 ? a[0] : "demo.log");
        var queue = new PriorityQueue<Line>(Comparator.comparing(Line::at));
        var free = new LocalDateTime[8];
        LocalDateTime next = LocalDateTime.now().minusHours(1);
        Arrays.fill(free, next);
        int order = 1000;
        while (true) {
            while (!next.isAfter(LocalDateTime.now().plusSeconds(1))) {
                for (int t = 0; t < free.length; t++) if (!free[t].isAfter(next)) { free[t] = call(queue, next, t + 1, order++); break; }
                next = next.plusNanos((long) ((0.5 + R.nextDouble() * 4) * 1e9));
            }
            var out = new StringBuilder();
            while (!queue.isEmpty() && !queue.peek().at().isAfter(LocalDateTime.now())) out.append(queue.poll().text());
            Files.writeString(file, out, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            Thread.sleep(300);
        }
    }

    static LocalDateTime call(Queue<Line> q, LocalDateTime t, int thread, int order) {
        t = log(q, t, thread, "web.OrderController", "Received POST /orders order=" + order);
        t = log(q, t.plusNanos(ms(5, 40)), thread, "service.OrderService", "Order validated order=" + order);
        double fate = R.nextDouble();
        if (fate < 0.03) {
            return log(q, t.plusNanos(ms(100, 900)), thread, "service.StockService", "Unhandled error for order=" + order
                    + "\njava.lang.NullPointerException: warehouse is null\n\tat com.acme.service.StockService.reserve(StockService.java:88)");
        }
        t = log(q, t.plusNanos(ms(20, 120)), thread, "service.StockService", "Stock reserved order=" + order);
        if (fate < 0.08) return t.plusSeconds(15); // the payment provider hangs and nothing is logged
        t = log(q, t.plusNanos(ms(200, fate > 0.9 ? 4000 : 700)), thread, "service.PaymentService", "Payment charged order=" + order);
        return log(q, t.plusNanos(ms(5, 30)), thread, "web.OrderController", "Response sent status=201 order=" + order);
    }
    static LocalDateTime log(Queue<Line> q, LocalDateTime t, int thread, String cls, String msg) {
        q.add(new Line(t, F.format(t) + " - http-nio-8080-exec-" + thread + " - com.acme." + cls + " - " + msg + "\n"));
        return t;
    }
    static long ms(int from, int to) { return (from + R.nextInt(to - from)) * 1_000_000L; }
}
