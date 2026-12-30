# Test evidence

**29 of 29** checks on the running app matched what was expected.

## Automated tests

| Storage | Passed | Failed | Skipped | Full output |
|---|---|---|---|---|
| sqlite | 52 | 0 | 0 | [output](results/tests-sqlite.txt) |
| postgresql | 52 | 0 | 0 | [output](results/tests-postgresql.txt) |
| mysql | 52 | 0 | 0 | [output](results/tests-mysql.txt) |

Kafka tests ran in all three. The test code is in [`src/test/java`](../src/test/java/io/github/watchmanla):

| Class | Covers |
|---|---|
| `ScenarioTest` | S01–S16 below, from the same log files |
| `WatcherTest` | Threads, time limits, restart, rotation, partial lines, large files, cross-site requests |
| `ApiTest` | Create, edit, pause, replay, delete, validation messages, settings, old-result cleanup |
| `KafkaTest` | Partitions, restart and replay, new records only, missing topic, unreachable server |
| `DatabaseTest` | Upgrade from the previous SQLite layout, duplicate names, unsupported database |
| `ParseTest` | Log formats, timestamp styles, patterns |

## Checks on the running app

| ID | Scenario | Expected | Actual | Result | Dummy logs |
|---|---|---|---|---|---|
| [S01](#s01) | Every call completes | 3 completed, 0 stopped, 0 open | 3 completed, 0 stopped, 0 open | Pass | [s01-all-complete.log](logs/s01-all-complete.log) |
| [S02](#s02) | A call stops part way and runs out of time | 1 completed, 1 stopped, 0 open | 1 completed, 1 stopped, 0 open | Pass | [s02-timeout.log](logs/s02-timeout.log) |
| [S03](#s03) | A thread is reused before the previous call finished | 1 completed, 1 stopped, 0 open | 1 completed, 1 stopped, 0 open | Pass | [s03-thread-reuse.log](logs/s03-thread-reuse.log) |
| [S04](#s04) | A call reaches the end but misses a step | 0 completed, 1 stopped, 0 open | 0 completed, 1 stopped, 0 open | Pass | [s04-skipped-step.log](logs/s04-skipped-step.log) |
| [S05](#s05) | Interleaved threads stay separate | 2 completed, 1 stopped, 0 open | 2 completed, 1 stopped, 0 open | Pass | [s05-interleaved.log](logs/s05-interleaved.log) |
| [S06](#s06) | The end arrives after the time limit | 0 completed, 1 stopped, 0 open | 0 completed, 1 stopped, 0 open | Pass | [s06-late-end.log](logs/s06-late-end.log) |
| [S07](#s07) | Work moves between threads, grouped by order id | 1 completed, 1 stopped, 0 open | 1 completed, 1 stopped, 0 open | Pass | [s07-async.log](logs/s07-async.log) |
| [S08](#s08) | One flow spread over two log files | 1 completed, 0 stopped, 0 open | 1 completed, 0 stopped, 0 open | Pass | [s08-web.log](logs/s08-web.log) [s08-worker.log](logs/s08-worker.log) |
| [S09](#s09) | A stack trace stays with the failed call | 0 completed, 1 stopped, 0 open | 0 completed, 1 stopped, 0 open | Pass | [s09-stack-trace.log](logs/s09-stack-trace.log) |
| [S10](#s10) | Your own message and Critical severity on failure | 0 completed, 1 stopped, 0 open | 0 completed, 1 stopped, 0 open | Pass | [s10-custom-message.log](logs/s10-custom-message.log) |
| [S11](#s11) | Count a message and the values inside it | 5 matches | 5 matches | Pass | [s11-message-count.log](logs/s11-message-count.log) |
| [S12](#s12) | Regular expression pattern | 2 matches | 2 matches | Pass | [s12-regex.log](logs/s12-regex.log) |
| [S13](#s13) | Spring Boot log layout | 1 completed, 0 stopped, 0 open | 1 completed, 0 stopped, 0 open | Pass | [s13-spring-boot.log](logs/s13-spring-boot.log) |
| [S14](#s14) | Logback default layout | 1 completed, 0 stopped, 0 open | 1 completed, 0 stopped, 0 open | Pass | [s14-logback.log](logs/s14-logback.log) |
| [S15](#s15) | Log format that does not fit the file | 0 completed, 0 stopped, 0 open | 0 completed, 0 stopped, 0 open | Pass | [s15-wrong-format.log](logs/s15-wrong-format.log) |
| [S16](#s16) | Log file that does not exist yet | 0 completed, 0 stopped, 0 open | 0 completed, 0 stopped, 0 open | Pass | – |
| [U01](#u01) | Try a watch on existing logs without saving | not saved | not saved | Pass | [s02-timeout.log](logs/s02-timeout.log) |
| [R01](#r01) | New lines are picked up; a silent call times out | 2 completed, 1 stopped, 0 open | 2 completed, 1 stopped, 0 open | Pass | [live.log](logs/live.log) |
| [R02](#r02) | A call split by log rotation | 1 completed, 0 stopped, 0 open | 1 completed, 0 stopped, 0 open | Pass | [rotate.log](logs/rotate.log) [rotate.log.1](logs/rotate.log.1) |
| [R03](#r03) | An unfinished call survives an app restart | 1 completed, 0 stopped, 0 open | 1 completed, 0 stopped, 0 open | Pass | [restart.log](logs/restart.log) |
| R04 | "Include logs already there" turned off | 0 completed, 0 stopped, 0 open | 0 completed, 0 stopped, 0 open | Pass | [control.log](logs/control.log) |
| [R05](#r05) | A paused watch reads nothing | 0 completed, 0 stopped, 0 open | 0 completed, 0 stopped, 0 open | Pass | [control.log](logs/control.log) |
| R06 | Resuming carries on from the same place | 1 completed, 0 stopped, 0 open | 1 completed, 0 stopped, 0 open | Pass | [control.log](logs/control.log) |
| [R07](#r07) | Read again from start | 2 completed, 0 stopped, 0 open | 2 completed, 0 stopped, 0 open | Pass | [control.log](logs/control.log) |
| [K01](#k01) | Kafka: 3 partitions, two servers with the same thread name | 3 completed, 1 stopped, 0 open | 3 completed, 1 stopped, 0 open | Pass | [kafka-records.txt](logs/kafka-records.txt) |
| [D01](#d01) | Scenarios S01-S12 stored in PostgreSQL | 12 of 12 as expected | 12 of 12 as expected | Pass | – |
| D01b | A second app on the same PostgreSQL database | Can't open the database: Another watchmanLA is already using this database | Can't open the database: Another watchmanLA is already using this database | Pass | – |
| [D02](#d02) | Scenarios S01-S12 stored in MySQL | 12 of 12 as expected | 12 of 12 as expected | Pass | – |
| D02b | A second app on the same MySQL database | Can't open the database: Another watchmanLA is already using this database | Can't open the database: Another watchmanLA is already using this database | Pass | – |

## Seen while reviewing the screenshots

These pass their checks but are worth improving:

- The flow list doesn't show which server a call ran on, so in K01 both servers appear only as `exec-1`.
- A watch on new lines only says "No log entries have been read yet. Check the source" while it is simply waiting (R05).
- With captured IDs, the default failure message repeats the raw pattern, such as `order={orderId}` (S07).

## Screenshots

<a id="s01"></a>
### S01 Every call completes

![s01](screenshots/s01.png)


<a id="s02"></a>
### S02 A call stops part way and runs out of time

![s02](screenshots/s02.png)

![s02-failed-call](screenshots/s02-failed-call.png)


<a id="s03"></a>
### S03 A thread is reused before the previous call finished

![s03](screenshots/s03.png)

![s03-failed-call](screenshots/s03-failed-call.png)


<a id="s04"></a>
### S04 A call reaches the end but misses a step

![s04](screenshots/s04.png)

![s04-failed-call](screenshots/s04-failed-call.png)


<a id="s05"></a>
### S05 Interleaved threads stay separate

![s05](screenshots/s05.png)

![s05-failed-call](screenshots/s05-failed-call.png)


<a id="s06"></a>
### S06 The end arrives after the time limit

![s06](screenshots/s06.png)

![s06-failed-call](screenshots/s06-failed-call.png)


<a id="s07"></a>
### S07 Work moves between threads, grouped by order id

![s07](screenshots/s07.png)

![s07-failed-call](screenshots/s07-failed-call.png)


<a id="s08"></a>
### S08 One flow spread over two log files

![s08](screenshots/s08.png)


<a id="s09"></a>
### S09 A stack trace stays with the failed call

![s09](screenshots/s09.png)

![s09-failed-call](screenshots/s09-failed-call.png)


<a id="s10"></a>
### S10 Your own message and Critical severity on failure

![s10](screenshots/s10.png)

![s10-failed-call](screenshots/s10-failed-call.png)


<a id="s11"></a>
### S11 Count a message and the values inside it

![s11](screenshots/s11.png)


<a id="s12"></a>
### S12 Regular expression pattern

![s12](screenshots/s12.png)


<a id="s13"></a>
### S13 Spring Boot log layout

![s13](screenshots/s13.png)


<a id="s14"></a>
### S14 Logback default layout

![s14](screenshots/s14.png)


<a id="s15"></a>
### S15 Log format that does not fit the file

![s15](screenshots/s15.png)


<a id="s16"></a>
### S16 Log file that does not exist yet

![s16](screenshots/s16.png)


<a id="u01"></a>
### U01 Try a watch on existing logs without saving

![ui-try-before-saving](screenshots/ui-try-before-saving.png)


<a id="r01"></a>
### R01 New lines are picked up; a silent call times out

![r01-before](screenshots/r01-before.png)

![r01-in-progress](screenshots/r01-in-progress.png)

![r01-timed-out](screenshots/r01-timed-out.png)


<a id="r02"></a>
### R02 A call split by log rotation

![r02-rotation](screenshots/r02-rotation.png)


<a id="r03"></a>
### R03 An unfinished call survives an app restart

![r03-before-restart](screenshots/r03-before-restart.png)

![r03-after-restart](screenshots/r03-after-restart.png)


<a id="r05"></a>
### R05 A paused watch reads nothing

![r05-paused](screenshots/r05-paused.png)


<a id="r07"></a>
### R07 Read again from start

![r07-read-again](screenshots/r07-read-again.png)


<a id="k01"></a>
### K01 Kafka: 3 partitions, two servers with the same thread name

![k01-kafka-source](screenshots/k01-kafka-source.png)

![k01-kafka-results](screenshots/k01-kafka-results.png)


<a id="d01"></a>
### D01 Scenarios S01-S12 stored in PostgreSQL

![d01-postgresql-overview](screenshots/d01-postgresql-overview.png)


<a id="d02"></a>
### D02 Scenarios S01-S12 stored in MySQL

![d02-mysql-overview](screenshots/d02-mysql-overview.png)


### Screens, forms and error messages

**all-scenarios-overview**

![all-scenarios-overview](screenshots/all-scenarios-overview.png)

**k02-missing-topic**

![k02-missing-topic](screenshots/k02-missing-topic.png)

**k03-server-down**

![k03-server-down](screenshots/k03-server-down.png)

**ui-dark-mode**

![ui-dark-mode](screenshots/ui-dark-mode.png)

**ui-first-run**

![ui-first-run](screenshots/ui-first-run.png)

**ui-phone**

![ui-phone](screenshots/ui-phone.png)

**ui-search**

![ui-search](screenshots/ui-search.png)

**ui-settings**

![ui-settings](screenshots/ui-settings.png)

**ui-source-error**

![ui-source-error](screenshots/ui-source-error.png)

**ui-source-preview**

![ui-source-preview](screenshots/ui-source-preview.png)

**ui-sources**

![ui-sources](screenshots/ui-sources.png)

**ui-watch-error**

![ui-watch-error](screenshots/ui-watch-error.png)

## Running it again

```sh
python3 evidence/make_scenarios.py          # rewrite the dummy logs
./mvnw package                              # tests
PUPPETEER=/path/to/puppeteer-core node evidence/capture.js /tmp/wla-evidence
python3 evidence/report.py
```

`capture.js` lists the variables that add the Kafka, PostgreSQL and MySQL screenshots. PostgreSQL and MySQL need an empty database. The files in `results/tests-*.txt` are saved test runs; rerunning doesn't rewrite them.
