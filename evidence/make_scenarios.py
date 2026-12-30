"""Writes the dummy log files and scenarios.json. Run from anywhere: python3 evidence/make_scenarios.py"""
import json, pathlib

HERE = pathlib.Path(__file__).parent
(HERE / "logs").mkdir(exist_ok=True)
DASH = "{timestamp} - {thread} - {class} - {message}"

def line(t, thread, msg, cls="c.a.OrderService"):
    return f"2026-12-30 {t} - {thread} - {cls} - {msg}"
def call(minute, thread, order, steps=4):
    msgs = [f"Received POST /orders order={order}", f"Order validated order={order}",
            f"Payment charged order={order}", f"Response sent order={order}"]
    return [line(f"{minute}:0{i},{i}00", thread, m) for i, m in enumerate(msgs[:steps])]
# A later line on an unrelated thread: it moves the log clock on, which proves earlier calls ran out of time.
BEAT = line("11:00:00,000", "scheduler-1", "heartbeat", "c.a.Health")

def flow(steps=("Order validated", "Payment charged"), group="thread", start="Received POST /orders",
         end="Response sent", within=10000, **extra):
    return dict(type="SEQUENCE", groupBy=group, start=start, steps=list(steps), end=end, withinMs=within, **extra)

scenarios = []
def add(id, title, files, watch, expect, format=DASH, path=None):
    for name, lines in files.items():
        (HERE / "logs" / name).write_text("".join(l + "\n" for l in lines))
    scenarios.append(dict(id=id, title=title, path="logs/" + (path or next(iter(files))), format=format,
                          watch=watch, expect=expect))

add("S01", "Every call completes", {"s01-all-complete.log":
    call("10:00", "exec-1", 101) + call("10:01", "exec-2", 102) + call("10:02", "exec-1", 103) + [BEAT]},
    flow(), dict(completed=3, incomplete=0))
add("S02", "A call stops part way and runs out of time", {"s02-timeout.log":
    call("10:00", "exec-1", 201) + call("10:01", "exec-2", 202, steps=2) + [BEAT]},
    flow(), dict(completed=1, incomplete=1, reasons=["TIMEOUT"],
                 messages=["Stopped after 'Order validated', expected 'Payment charged'"]))
add("S03", "A thread is reused before the previous call finished", {"s03-thread-reuse.log":
    [line("10:00:00,000", "exec-1", "Received POST /orders order=301"), line("10:00:01,000", "exec-1", "Order validated order=301"),
     line("10:00:02,000", "exec-1", "Received POST /orders order=302"), line("10:00:03,000", "exec-1", "Order validated order=302"),
     line("10:00:04,000", "exec-1", "Payment charged order=302"), line("10:00:05,000", "exec-1", "Response sent order=302"), BEAT]},
    flow(), dict(completed=1, incomplete=1, reasons=["RESTARTED"]))
add("S04", "A call reaches the end but misses a step", {"s04-skipped-step.log":
    [line("10:00:00,000", "exec-1", "Received POST /orders order=401"), line("10:00:01,000", "exec-1", "Order validated order=401"),
     line("10:00:02,000", "exec-1", "Response sent order=401"), BEAT]},
    flow(), dict(completed=0, incomplete=1, reasons=["SKIPPED"], messages=["Finished without 'Payment charged'"]))
a, b, c = call("10:00", "exec-1", 501), call("10:00", "exec-2", 502), call("10:00", "exec-3", 503, steps=3)
add("S05", "Interleaved threads stay separate", {"s05-interleaved.log":
    [l for group in zip(a, b, c + [None]) for l in group if l] + [BEAT]},
    flow(), dict(completed=2, incomplete=1, reasons=["TIMEOUT"]))
add("S06", "The end arrives after the time limit", {"s06-late-end.log":
    call("10:00", "exec-1", 601, steps=3) + [line("10:00:45,000", "exec-1", "Response sent order=601"), BEAT]},
    flow(), dict(completed=0, incomplete=1, reasons=["TIMEOUT"]))
add("S07", "Work moves between threads, grouped by order id", {"s07-async.log":
    [line("10:00:00,000", "exec-1", "Received POST /orders order=A1"), line("10:00:00,100", "exec-1", "Received POST /orders order=B2"),
     line("10:00:01,000", "pool-3", "Order validated order=A1"), line("10:00:01,100", "pool-4", "Order validated order=B2"),
     line("10:00:02,000", "pool-9", "Payment charged order=A1"), line("10:00:03,000", "pool-2", "Response sent order=A1"), BEAT]},
    flow(group="orderId", start="Received POST /orders order={orderId}", steps=["Order validated order={orderId}",
         "Payment charged order={orderId}"], end="Response sent order={orderId}"),
    dict(completed=1, incomplete=1, reasons=["TIMEOUT"]))
add("S08", "One flow spread over two log files", {
    "s08-web.log": [line("10:00:00,000", "exec-1", "Received POST /orders order=C3"), BEAT],
    "s08-worker.log": [line("10:00:01,000", "w-1", "Order validated order=C3"), line("10:00:02,000", "w-1", "Payment charged order=C3"),
                       line("10:00:03,000", "w-1", "Response sent order=C3")]},
    flow(group="orderId", start="Received POST /orders order={orderId}", steps=["Order validated order={orderId}",
         "Payment charged order={orderId}"], end="Response sent order={orderId}"),
    dict(completed=1, incomplete=0), path="s08-*.log")
add("S09", "A stack trace stays with the failed call", {"s09-stack-trace.log":
    call("10:00", "exec-1", 901, steps=2) + [line("10:00:02,000", "exec-1", "Unhandled error order=901"),
     "java.lang.NullPointerException: warehouse is null", "\tat com.acme.StockService.reserve(StockService.java:88)", BEAT]},
    flow(), dict(completed=0, incomplete=1, unparsed=0, lineContains="StockService.java:88"))
add("S10", "Your own message and Critical severity on failure", {"s10-custom-message.log":
    call("10:00", "exec-7", 1001, steps=2) + [BEAT]},
    flow(start="Received POST /orders order={order}", message="Order {order} on {thread} died after '{lastStep}'", severity="CRITICAL"),
    dict(completed=0, incomplete=1, messages=["Order 1001 on exec-7 died after 'Order validated'"]))
add("S11", "Count a message and the values inside it", {"s11-message-count.log":
    [line(f"10:{i:02d}:00,000", "exec-1", f"Payment failed for customer={c} code={k}") for i, (c, k) in
     enumerate([("acme", 402), ("acme", 402), ("globex", 500), ("acme", 402), ("initech", 500)])]},
    dict(type="MATCH", pattern="Payment failed for customer={customer} code={code}"),
    dict(matches=5, top={"customer": "acme", "code": "402"}))
add("S12", "Regular expression pattern", {"s12-regex.log":
    [line(f"10:00:0{i},000", "exec-1", f"Query took {ms}ms") for i, ms in enumerate([12, 2400, 35, 9100])]},
    dict(type="MATCH", pattern=r"regex: took (?<ms>\d{4,})ms"), dict(matches=2))
add("S13", "Spring Boot log layout", {"s13-spring-boot.log": [
    f"2026-12-30T10:00:0{i}.000+05:30  INFO 4242 --- [shop] [nio-8080-exec-1] c.a.OrderController : {m}" for i, m in
    enumerate(["Received POST /orders", "Order validated", "Payment charged", "Response sent"])]},
    flow(), dict(completed=1, incomplete=0), format="{timestamp} {level} {pid} --- [{app}] [{thread}] {class} : {message}")
add("S14", "Logback default layout", {"s14-logback.log": [
    f"10:00:0{i}.000 [main] INFO  c.a.Orders - {m}" for i, m in
    enumerate(["Received POST /orders", "Order validated", "Payment charged", "Response sent"])]},
    flow(), dict(completed=1, incomplete=0), format="{timestamp} [{thread}] {level} {class} - {message}")
add("S15", "Log format that does not fit the file", {"s15-wrong-format.log":
    ["Dec 30 host kernel: something unrelated", "Dec 30 host kernel: more of the same", "not a log line at all"]},
    flow(), dict(completed=0, incomplete=0, unparsed=3, events=0))
add("S16", "Log file that does not exist yet", {}, flow(), dict(completed=0, incomplete=0, events=0), path="s16-not-there.log")

(HERE / "scenarios.json").write_text(json.dumps(scenarios, indent=2) + "\n")
print(len(scenarios), "scenarios")
