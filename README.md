# watchmanLA

[![build](https://github.com/irshad350/watchmanLA/actions/workflows/build.yml/badge.svg)](https://github.com/irshad350/watchmanLA/actions/workflows/build.yml) [![license](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

Watches logs for what happened, and for **what should have happened but didn't**.

Describe a flow, such as one API call, as the messages it should log. watchmanLA follows every call through your existing logs, shows which ones stopped part way and after which step, and how long each step takes. You don't change your application, and your logs stay where they are. Only the results are stored.

![How far API calls get, and which ones stopped part way](docs/images/4-results.png)

- Reads **log files** (with rotation) and **Kafka** topics
- Stores configuration and results in **SQLite** (default), **PostgreSQL** or **MySQL**
- Everything is set up in a **web UI**; there are no configuration files to write
- One Java jar

> **Status:** early (`0.1.0-SNAPSHOT`). Tested with generated logs, not yet on a production system. There is **no login**: read [Security](#security) before exposing it.

## Contents

- [Why](#why)
- [A tour with screenshots](#a-tour-with-screenshots)
- [Quick start](#quick-start)
- [Concepts](#concepts)
- [Log sources](#log-sources)
- [Watches](#watches)
- [Reading the results](#reading-the-results)
- [Configuration](#configuration)
- [Storage](#storage)
- [Running as a service](#running-as-a-service)
- [Security](#security)
- [HTTP API](#http-api)
- [How it works](#how-it-works)
- [Limits](#limits)
- [Troubleshooting](#troubleshooting)
- [Development](#development)
- [Roadmap](#roadmap)
- [License](#license)

## Why

Most log tools help you search for lines that exist. The harder problem is the line that never appeared: a request that was received but never answered, or a payment that started and was not confirmed. No error is logged, so there is nothing to search for.

watchmanLA works from your description of what should happen. Many Java applications have no trace IDs but do log the thread name, which is often enough to follow one request.

## A tour with screenshots

The example is an order API running on Tomcat. A healthy call writes five log lines on one thread:

```
Received POST /orders → Order validated → Stock reserved → Payment charged → Response sent
```

Some calls stop part way. These are the steps to find them.

### 1. Start with nothing

On first run there is nothing to configure in files. The page asks for a log source.

![First run: a button to add a log source](docs/images/1-start.png)

### 2. Point it at your logs

Enter a file path or a Kafka topic. watchmanLA suggests the log format and shows how your latest lines are split into timestamp, thread, class and message, so a wrong format is obvious before you save.

![Adding a log source, with a preview of parsed lines](docs/images/2-add-source.png)

### 3. Describe what should happen

List the messages one call should log, in order, and how long it may take. **Follow each: `thread`** keeps calls that run at the same time apart. **Try on existing logs** shows what would be found before you save.

![Creating a watch with a start, three steps, an end and a time limit](docs/images/3-create-watch.png)

### 4. See where calls stop

The bars show how many calls reached each step, so the failing step stands out. You also get the typical and slowest call times, and a list of the calls that did not finish.

![Results: calls reaching each step, timings and failed calls](docs/images/4-results.png)

### 5. Open one failed call

See which steps appeared, which never did, and the call's own log lines, here with the stack trace that explains it.

![One failed call with its steps and stack trace](docs/images/5-failed-call.png)

### 6. Count a message

A second kind of watch counts a message over time, and the values inside it.

![A message watch showing matches over time](docs/images/6-message-watch.png)

### 7. Keep an eye on everything

The overview lists every watch and the latest problems.

![Overview of all watches and recent problems](docs/images/7-overview.png)

## Quick start

You need **Java 21 or newer**. Maven is not required: the project includes a wrapper, which downloads it on first use.

```sh
git clone https://github.com/irshad350/watchmanLA.git
cd watchmanLA
./mvnw package
java -jar target/watchman-la.jar
```

On Windows, use `mvnw.cmd package`. Open http://localhost:7070.

### Try it with sample logs

In a second terminal, write a pretend order API log. It starts with an hour of history and keeps going until you press Ctrl+C.

```sh
java examples/DemoLog.java demo.log
```

1. **Add a log source.** Name it `order-api` and enter the full path of `demo.log`. The format is suggested for you.
2. **Create a watch** with these values:

   | Field | Value |
   |---|---|
   | Watch for | A flow that should finish |
   | Follow each | `thread` |
   | Starts with | `Received POST /orders` |
   | Then | `Order validated`, `Stock reserved`, `Payment charged` |
   | Ends with | `Response sent` |
   | Finished within | 10 seconds |

3. Press **Try on existing logs** to preview, then **Create watch**.

Some calls in the sample fail on purpose. Open one to see the step where it stopped and its stack trace.

## Concepts

| Term | Meaning |
|---|---|
| **Log source** | Where to read (files or a Kafka topic) and how a line is laid out |
| **Watch** | What to look for in one source |
| **Flow** | One run of a sequence watch, such as one API call |
| **Entry** | One log line, plus any lines that belong to it, such as a stack trace |
| **Instance** | Which application wrote an entry: the file path, or for Kafka see [below](#kafka) |

## Log sources

### Files

Enter a path, or a pattern that matches several files:

| Path | Reads |
|---|---|
| `/var/log/app/app.log` | One file |
| `/var/log/app/*.log` | Every `.log` file in the folder |
| `/var/log/**/app.log` | Matching files in subfolders, up to 10 levels |
| `~/logs/app.log` | A path in your home folder |

- A file that doesn't exist yet is picked up when it appears.
- **Rotation** is handled, both rename and truncate. A renamed file is read to its end. A file that was both rotated and removed while watchmanLA was stopped can't be read.
- Compressed files (`.gz`, `.zip`, `.bz2`, `.xz`, `.zst`) are skipped.
- Files are read as UTF-8.

### Kafka

Enter the server addresses (such as `localhost:9092`, comma separated) and a topic.

- Each record is one entry. A stack trace must be in the same record as its message.
- Each watch reads every partition and saves its position in watchmanLA's database. It joins no consumer group and commits nothing to Kafka.
- Entries from different partitions are put in time order before they are matched.
- Thread names are only unique within one application instance. Name the instance in a record header called `instance` or `host`, or with `{instance}` or `{host}` in the format. Otherwise the whole topic is treated as one instance.
- Records are read as text. JSON records are not split into fields.

![A Kafka watch following two servers across three partitions](evidence/screenshots/k01-kafka-results.png)

For TLS or SASL, put [Kafka client properties](https://kafka.apache.org/documentation/#consumerconfigs) in a file on the watchmanLA machine and enter its path as the **Settings file**. Passwords then stay out of the database and the UI. For example:

```properties
security.protocol=SASL_SSL
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="watchman" password="change-me";
ssl.truststore.location=/etc/watchman-la/truststore.jks
ssl.truststore.password=change-me
```

### Log format

Write one line of your log with placeholders in place of the values. This line:

```
2026-01-05 10:00:00,123 - http-nio-8080-exec-5 - com.acme.OrderService - Order validated
```

is described by:

```
{timestamp} - {thread} - {class} - {message}
```

- `{message}` is required. Watches search the message and any lines attached to it.
- `{thread}`, `{level}`, `{class}` and `{pid}` are recognised. Any other name, such as `{traceId}`, becomes a field you can group by.
- Put some text or a space between two placeholders.
- Leave the format empty to treat every line as a message. File lines are timed when read; Kafka records use the record's timestamp.
- In files, a line that doesn't fit is attached to the entry before it; if there is none, it is counted as unreadable. In Kafka, a record whose first line doesn't fit is counted as unreadable.

The form suggests a format and shows how your latest lines read with it. Common starting points:

| Logs from | Format |
|---|---|
| Spring Boot | `{timestamp} {level} {pid} --- [{app}] [{thread}] {class} : {message}` |
| Logback default | `{timestamp} [{thread}] {level} {class} - {message}` |
| Log4j | `{timestamp} {level} [{thread}] {class} - {message}` |
| Tomcat | `{timestamp} {level} [{thread}] {class} {message}` |

Recognised timestamps, with optional fractions of a second and time zone:

- `2026-01-05 10:00:00` and `2026-01-05T10:00:00`
- `2026/01/05 10:00:00`
- `05-Jan-2026 10:00:00` and `05/Jan/2026:10:00:00`
- `10:00:00` (taken as today)
- Epoch seconds or milliseconds

A timestamp without a time zone is read in the time zone of the watchmanLA machine.

## Watches

### Message patterns

Both kinds of watch use the same patterns. They are case sensitive.

| You write | It matches |
|---|---|
| `Payment charged` | Any message containing that text |
| `order={orderId}` | The same, and captures the value as `orderId` |
| `regex: took (?<ms>\d{4,})ms` | A [Java regular expression](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/regex/Pattern.html); named groups are captured |

A `{name}` value ends at a space, comma, semicolon, quote or bracket.

### A flow that should finish

| Setting | Meaning |
|---|---|
| **Follow each** | The field that tells flows apart: `thread`, a field from the format, or a captured name |
| **Starts with** | The message that opens a flow |
| **Then** | Steps expected in order (optional if there is an end) |
| **Ends with** | The message that closes it (optional if there are steps) |
| **Finished within** | The time allowed from the start |
| **Message when it doesn't finish** | Optional text of your own |
| **Severity** | Info, Warning or Critical; shown with the result |

A flow ends in one of these ways:

| Outcome | What happened |
|---|---|
| Completed | Every step appeared in order |
| Ran out of time | The time limit passed first |
| Next flow started first | A new start arrived with the same value, so the earlier one never finished |
| Missed a step | The last message arrived, but an earlier step did not |

Time limits are measured with the timestamps in the logs, so an old file gives the same answer as a live one. When a source goes quiet, the clock on the watchmanLA machine is used instead, with a few extra seconds of allowance.

**Choosing what to follow**

- Use `thread` when one thread handles a whole request, as in a typical Tomcat application. Threads with the same name in different files are kept apart.
- Use an ID such as `traceId` or `orderId` when work moves between threads (`@Async`, `CompletableFuture`, WebFlux). IDs are followed across every file the source matches. The ID must be in the format, or captured by **every** message in the watch:

  ```
  Starts with   Received order={orderId}
  Then          Charged order={orderId}
  Ends with     Shipped order={orderId}
  ```

**Your own message** can use `{watch}`, `{lastStep}`, `{missingStep}`, any field or captured value:

```
Order {orderId} on {thread} stopped after '{lastStep}'
```

### A message that appears

Enter one pattern. watchmanLA counts the matches over time and lists the most common values of each captured name and format field.

![Counting a message and the values inside it](evidence/screenshots/s11.png)

### Options when creating and editing

- **Include logs already there:** on by default. Turn it off to watch only new entries.
- **Try on existing logs:** shows what the watch would find and saves nothing. It reads up to 64 MB or 30 seconds.
- **Editing the rules** starts the results fresh from new entries. Use **Read again from start** to apply the new rules to older logs.
- **Pause** keeps the position; **Resume** carries on from there.
- **Read again from start** clears the results and rereads. Results from logs that have since been deleted or expired are lost.

## Reading the results

- **Overview:** every watch with its state and counts, and the latest problems.
- **Watch page:** how many flows reached each step, the typical and slowest times, and a searchable list.
- **Flow page:** which steps appeared, the gap between them, and the log lines.

| Watch state | Meaning |
|---|---|
| Watching | Reading normally |
| Starting | Not read yet |
| Paused | Paused by you |
| No logs yet | Nothing to read so far |
| Format doesn't fit | Lines were found but none could be read |
| Can't read logs | A file or server error; the watch page shows it |

"Typical" is the median. "Slowest 5% take over" is the 95th percentile.

## Configuration

### Command line

| Option | Default | Description |
|---|---|---|
| `--port <n>` | `7070` | Port for the web UI |
| `--host <name>` | `127.0.0.1` | Address to listen on |
| `--data <file>` | `~/.watchman-la/watchman.db` | SQLite database file |
| `--db-url <url>` | | Use PostgreSQL or MySQL instead of SQLite |
| `--db-user <name>` | | User for that server |
| `--help` | | Show the options |

### Environment variables

| Variable | Description |
|---|---|
| `WATCHMAN_DB_URL` | Same as `--db-url` |
| `WATCHMAN_DB_USER` | Same as `--db-user` |
| `WATCHMAN_DB_PASSWORD` | Database password. There is no command line option, so it doesn't show in the process list |

### Settings in the UI

| Setting | Default | Range |
|---|---|---|
| Keep results for | 30 days | 1 to 3650 |
| Check logs every | 1000 ms | 200 to 60000 |

Retention counts from when a result was recorded. Old results are removed hourly.

## Storage

All sources, watches, settings, results, read positions and unfinished flows are in one database. Table names start with `wla_`.

### SQLite (default)

Nothing to set up. The folder is created readable by your user only. To back up, stop watchmanLA and copy the `.db` file, or run this while it is running:

```sh
sqlite3 ~/.watchman-la/watchman.db ".backup watchman-backup.db"
```

### PostgreSQL or MySQL

Create an empty database and a user that can create tables in it, then:

```sh
export WATCHMAN_DB_PASSWORD='...'
java -jar target/watchman-la.jar --db-url jdbc:postgresql://localhost:5432/watchman --db-user watchman
java -jar target/watchman-la.jar --db-url jdbc:mysql://localhost:3306/watchman --db-user watchman
```

- Only one watchmanLA can use a database at a time; a second one refuses to start.
- Switching databases starts empty. Nothing is copied from SQLite.
- If the server restarts, watchmanLA reconnects by itself.
- **MySQL with a self-signed certificate**, the default on a fresh server, refuses the login with a `caching_sha2_password` error. On a trusted network add `?sslMode=trust` to the URL. Across an untrusted one, use `?sslMode=verify-full&serverSslCert=/path/to/ca.pem`.

## Running as a service

An example `systemd` unit for Linux (adjust paths and user; this example is not part of the tests):

```ini
[Unit]
Description=watchmanLA
After=network.target

[Service]
User=watchman
ExecStart=/usr/bin/java -jar /opt/watchman-la/watchman-la.jar --data /var/lib/watchman-la/watchman.db
Restart=on-failure
SuccessExitStatus=143

[Install]
WantedBy=multi-user.target
```

The user needs read access to the log files. New flows that fail are also printed to standard output, if they started within the last hour.

## Security

- **There is no login or HTTPS.** Anyone who can open the UI can read any file the process can read, by adding it as a source.
- It listens on `127.0.0.1` by default. To use it from another machine, prefer an SSH tunnel: `ssh -L 7070:localhost:7070 user@server`.
- If you must share it, put it behind a reverse proxy that adds login and HTTPS. A proxy on the same machine must send `Host: localhost`.
- Run it as a user that can read only the logs it needs.
- **Results contain log lines.** Protect the database as you protect the logs, and mind personal data in them.
- When listening on loopback, requests with another `Host` name are refused. Requests that change anything must be `application/json`, which stops other websites from posting to it.

## HTTP API

The UI uses a JSON API that you can script. It may change before 1.0.

| Method and path | Does |
|---|---|
| `GET /api/overview` | Watches with counts, and latest problems |
| `GET /api/sources` | List sources |
| `POST /api/sources`, `PUT` and `DELETE /api/sources/{id}` | Create, change, delete |
| `POST /api/preview` | Show how a source reads |
| `POST /api/watches`, `PUT` and `DELETE /api/watches/{id}` | Create, change, delete |
| `GET /api/watches/{id}` | Statistics |
| `POST /api/watches/test` | Try a watch without saving |
| `PUT /api/watches/{id}/enabled` | Pause or resume: `{"enabled": false}` |
| `POST /api/watches/{id}/replay` | Read again from start |
| `GET /api/watches/{id}/flows` | Flows; `status`, `q`, `limit`, `offset` |
| `GET /api/watches/{id}/matches` | Matches; `q`, `limit`, `offset` |
| `GET /api/flows/{id}` | One flow with its lines |
| `GET` and `PUT /api/settings` | Read or change settings |

`status` is `COMPLETED` or `INCOMPLETE`. `limit` is at most 200. Send `Content-Type: application/json` on every request except `GET`.

```sh
# Add a source; the reply holds its id
curl -s -X POST localhost:7070/api/sources -H 'Content-Type: application/json' -d '{
  "name": "order-api", "type": "FILE", "path": "/var/log/order-api/*.log",
  "format": "{timestamp} - {thread} - {class} - {message}"}'

# Watch it (use the source id from above)
curl -s -X POST localhost:7070/api/watches -H 'Content-Type: application/json' -d '{
  "name": "Create order", "sourceId": 1, "includeExisting": true,
  "definition": {"type": "SEQUENCE", "groupBy": "thread", "start": "Received POST /orders",
    "steps": ["Order validated"], "end": "Response sent", "withinMs": 10000, "severity": "CRITICAL"}}'

# List the calls that stopped part way
curl -s 'localhost:7070/api/watches/1/flows?status=INCOMPLETE'
```

For Kafka use `"type": "KAFKA"` with `brokers`, the topic as `path`, and optionally `settingsFile`. For a message watch the definition is `{"type": "MATCH", "pattern": "..."}`.

## How it works

```
files / Kafka ─► reader ─► format parser ─► engine ─► database ◄─► web UI and API
```

| Package | Role |
|---|---|
| `parse` | Log formats and message patterns |
| `read` | `SourceReader`, with readers for files and Kafka |
| `engine` | Turns entries into flows and matches |
| `store` | Configuration, results, read positions, unfinished flows |
| `web` | JSON API and UI (`src/main/resources/ui`, plain JavaScript, no build step) |

Each watch reads its source independently. Its read position is saved in the same transaction as its results, so after a crash it neither loses nor repeats anything, provided the unread logs still exist.

## Limits

| What | Limit |
|---|---|
| One entry, including its stack trace | About 64 KB |
| Lines kept per flow | 200, of 4 KB each |
| Line kept per match | 8 KB |
| Statistics on a watch page | Latest 5,000 results |

Throughput has not been benchmarked. Watches are processed one after another in a single thread.

### Known rough edges

- The list of flows doesn't show which instance each ran on; open a flow to see it.
- A watch on new entries only says "Check the source" while it is simply waiting.
- With captured IDs, the default failure message repeats the raw pattern, such as `order={orderId}`. Set your own message to avoid this.

## Troubleshooting

| Problem | Try |
|---|---|
| `Port 7070 is already in use` | Start with `--port 7071` |
| Format doesn't fit | Open the source and compare the preview with a real line |
| Nothing found | Check capitals and spelling against a real message, then use **Try on existing logs** |
| Calls reported as stopped that did finish | Increase the time limit, or follow an ID if work changes threads |
| Lines "couldn't be placed in a flow" | Capture the followed ID in every message, or add it to the format |
| `Another watchmanLA is already using this database` | Stop the other copy, or use another database |
| `caching_sha2_password` error | See the MySQL note under [Storage](#postgresql-or-mysql) |
| Kafka times out | Check the address from this machine, and that the broker's advertised address is reachable |

## Development

```sh
./mvnw test       # tests
./mvnw package    # tests, then target/watchman-la.jar
```

Tests use SQLite and skip Kafka by default. To cover everything:

| Variable | Purpose |
|---|---|
| `WATCHMAN_TEST_KAFKA` | Broker address; the tests create topics on it |
| `WATCHMAN_TEST_DB_URL`, `_USER`, `_PASSWORD` | A PostgreSQL or MySQL database. **Its `wla_` tables are dropped** |

Test cases, sample logs, results and screenshots are in [evidence](evidence/README.md). To add a scenario, edit `evidence/make_scenarios.py` and run it.

**Contributing:** see [CONTRIBUTING.md](CONTRIBUTING.md).

## Roadmap

Ideas, in no fixed order:

- Alerts by webhook
- "This should appear by 2am" watches
- JSON log records
- Login
- JSONL file storage
- More queue types

## License

[Apache 2.0](LICENSE).

The jar bundles libraries under their own licenses: Jackson, SQLite JDBC and Kafka clients (Apache 2.0, with their native compression libraries under their own terms), PostgreSQL JDBC (BSD 2-Clause), MariaDB Connector/J (LGPL 2.1, also used for MySQL) and SLF4J (MIT).
