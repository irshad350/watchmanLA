"""Builds evidence/README.md from scenarios.json, results/app-run.json and the test output in results/."""
import json, pathlib, re

HERE = pathlib.Path(__file__).parent
run = json.loads((HERE / "results/app-run.json").read_text())
scenarios = {s["id"]: s for s in json.loads((HERE / "scenarios.json").read_text())}
RUNTIME = {"R01": ["live.log"], "R02": ["rotate.log", "rotate.log.1"], "R03": ["restart.log"],
           "R04": ["control.log"], "R05": ["control.log"], "R06": ["control.log"], "R07": ["control.log"],
           "K01": ["kafka-records.txt"], "U01": ["s02-timeout.log"]}

def logs(id):
    if id in scenarios:
        found = sorted((HERE).glob(scenarios[id]["path"]))
        names = [p.name for p in found]
    else:
        names = RUNTIME.get(id, [])
    return " ".join(f"[{n}](logs/{n})" for n in names) or "–"

out = ["# Test evidence", "",
       f"**{sum(r['ok'] for r in run['rows'])} of {len(run['rows'])}** checks on the running app matched what was expected.", "",
       "## Automated tests", "", "| Storage | Passed | Failed | Skipped | Full output |", "|---|---|---|---|---|"]
for name in ["sqlite", "postgresql", "mysql"]:
    text = (HERE / f"results/tests-{name}.txt").read_text()
    n = lambda what: re.search(rf"(\d+) tests {what}", text).group(1)
    out.append(f"| {name} | {n('successful')} | {n('failed')} | {n('skipped')} | [output](results/tests-{name}.txt) |")
out += ["", "Kafka tests ran in all three. The test code is in [`src/test/java`](../src/test/java/io/github/watchmanla):", "",
        "| Class | Covers |", "|---|---|",
        "| `ScenarioTest` | S01–S16 below, from the same log files |",
        "| `WatcherTest` | Threads, time limits, restart, rotation, partial lines, large files, cross-site requests |",
        "| `ApiTest` | Create, edit, pause, replay, delete, validation messages, settings, old-result cleanup |",
        "| `KafkaTest` | Partitions, restart and replay, new records only, missing topic, unreachable server |",
        "| `DatabaseTest` | Upgrade from the previous SQLite layout, duplicate names, unsupported database |",
        "| `ParseTest` | Log formats, timestamp styles, patterns |",
        "", "## Checks on the running app", "", "| ID | Scenario | Expected | Actual | Result | Dummy logs |", "|---|---|---|---|---|---|"]
for r in run["rows"]:
    link = f"[{r['id']}](#{r['id'].lower()})" if r["shots"] else r["id"]
    out.append(f"| {link} | {r['title']} | {r['expected']} | {r['actual']} | {'Pass' if r['ok'] else '**FAIL**'} | {logs(r['id'])} |")

out += ["", "## Seen while reviewing the screenshots", "",
        "These pass their checks but are worth improving:", "",
        "- The flow list doesn't show which server a call ran on, so in K01 both servers appear only as `exec-1`.",
        "- A watch on new lines only says \"No log entries have been read yet. Check the source\" while it is simply waiting (R05).",
        "- With captured IDs, the default failure message repeats the raw pattern, such as `order={orderId}` (S07).",
        "", "## Screenshots"]
used = set()
def image(name):
    used.add(name)
    return [f"![{name}](screenshots/{name}.png)", ""]
for r in run["rows"]:
    if not r["shots"]:
        continue
    out += ["", f'<a id="{r["id"].lower()}"></a>', f"### {r['id']} {r['title']}", ""]
    for s in r["shots"]:
        out += image(s)
out += ["", "### Screens, forms and error messages", ""]
for p in sorted((HERE / "screenshots").glob("*.png")):
    if p.stem not in used:
        out += [f"**{p.stem}**", ""] + image(p.stem)

out += ["## Running it again", "", "```sh",
        "python3 evidence/make_scenarios.py          # rewrite the dummy logs",
        "./mvnw package                              # tests",
        "PUPPETEER=/path/to/puppeteer-core node evidence/capture.js /tmp/wla-evidence",
        "python3 evidence/report.py", "```", "",
        "`capture.js` lists the variables that add the Kafka, PostgreSQL and MySQL screenshots. "
        "PostgreSQL and MySQL need an empty database. The files in `results/tests-*.txt` are saved test runs; rerunning doesn't rewrite them.", ""]
(HERE / "README.md").write_text("\n".join(out))
