# watchmanLA

[![build](https://github.com/irshad350/watchmanLA/actions/workflows/build.yml/badge.svg)](https://github.com/irshad350/watchmanLA/actions/workflows/build.yml) [![license](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

Watches logs for what happened, and for **what should have happened but didn't**.

Describe what one request should log. watchmanLA follows every request through your existing logs and shows which ones stopped part way, at which step, and how long each step takes. You don't change your application, your logs stay where they are, and only the results are stored.

![Overview of watches and the latest unfinished requests](docs/images/7-overview.png)

- Reads **log files** (with rotation) and **Kafka** topics
- Stores results in **SQLite** (default), **PostgreSQL** or **MySQL**
- Configured entirely in a **web UI**
- Runs as one Java jar or a Docker container

> **Status:** early release (`0.1.0-SNAPSHOT`), tested with generated logs and not yet on a production system. There is **no login**: read [Security](#security) before exposing it.

## Contents

- [Problem statement](#problem-statement)
- [What existing log monitoring tools cover](#what-existing-log-monitoring-tools-cover)
- [How watchmanLA addresses it](#how-watchmanla-addresses-it)
- [Getting started](#getting-started)
- [Log sources](#log-sources)
- [Watches](#watches)
- [Deployment](#deployment)
- [Security](#security)
- [Troubleshooting](#troubleshooting)
- [Limitations and roadmap](#limitations-and-roadmap)
- [Documentation and contributing](#documentation-and-contributing)
- [License](#license)

## Problem statement

Some of the most costly failures log nothing at all.

- A request is received, but no response is ever sent.
- A payment starts and is never confirmed.
- A call stops between two steps because a thread hangs or a downstream service never answers.

There is no error line to search for and nothing for an alert to match. The only evidence is a line that **should** be there and isn't. Finding it usually means someone reading logs by hand: searching for one thread name, scrolling past other requests, and working out which step came last. That is slow, it happens only after a customer complains, and it doesn't tell you how often it happens.

Many Java applications also have no trace IDs and can't easily be changed to add them. They do, however, log the thread name.

## What existing log monitoring tools cover

Broadly, existing tools do these well:

| Kind of tool | What it covers | What is still hard |
|---|---|---|
| Central log search platforms | Collect, index and search large volumes of logs; dashboards and alerts | You ship and store all logs first, which costs infrastructure and money. You search for lines that exist |
| Log shippers and pipelines | Read, parse, filter and forward logs | They move data; analysis happens somewhere else |
| File watchers and pattern alerters | Alert when a line matches a pattern | Each line is judged alone, not as part of a request |
| Event correlation engines | Relate events using rules, including timeouts | Often need a rule language and separate storage and reporting |
| Tracing and performance monitoring | Follow requests across services with timings | Usually need the application to be instrumented |

This is a summary of categories, not a review of every product. Some can detect missing steps with enough configuration. The gap watchmanLA aims at is doing it **directly, from the logs you already have, with little setup**.

## How watchmanLA addresses it

You describe what should happen, and watchmanLA tells you when it didn't.

| Problem | What watchmanLA does |
|---|---|
| A missing line can't be searched for | A watch lists the expected steps and a time limit; unfinished flows are reported with the step where they stopped |
| No trace IDs | Follows each request by thread name, or by any ID in your messages, without changing the application |
| One thread serves many requests | A new start on the same thread closes the previous flow as unfinished |
| Not knowing how often or where | Counts per step, typical and slowest times, and each failed call's log lines |
| Shipping and storing everything | Reads files or Kafka where they are and stores only the results |
| Heavy setup | One jar or one container, a web UI, SQLite by default |

watchmanLA works alongside a log search platform; it doesn't replace one.

## Getting started

### 1. Run it

**With Java** (21 or newer; the included wrapper downloads Maven):

```sh
git clone https://github.com/irshad350/watchmanLA.git
cd watchmanLA
./mvnw package                        # Windows: mvnw.cmd package
java -jar target/watchman-la.jar
```

To create sample logs, leave this running in a second terminal:

```sh
java examples/DemoLog.java demo.log
```

**With Docker** (Compose required, Java not needed), including sample logs:

```sh
git clone https://github.com/irshad350/watchmanLA.git
cd watchmanLA
mkdir -p logs
docker compose --profile demo up -d --build
```

Then open http://localhost:7070. The sample is an order API whose healthy requests log five lines on one thread, and some requests fail on purpose.

### 2. Add a log source

Press **Add a log source** and name it `order-api`. For the path, enter `/logs/demo.log` with Docker, or the full path of `demo.log` with Java. The log format is suggested, and a preview shows how your lines are read.

![Adding a log source, with a preview of parsed lines](docs/images/2-add-source.png)

### 3. Create a watch

| Field | Value for the sample |
|---|---|
| Watch for | A flow that should finish |
| Follow each | `thread` |
| Starts with | `Received POST /orders` |
| Then | `Order validated`, `Stock reserved`, `Payment charged` |
| Ends with | `Response sent` |
| Finished within | 10 seconds |

**Try on existing logs** previews the outcome. Then press **Create watch**.

![Creating a watch with a start, three steps, an end and a time limit](docs/images/3-create-watch.png)

### 4. Find where requests stop

See how many requests reached each step, how long they take, and which did not finish.

![Requests reaching each step, timings and failures](docs/images/4-results.png)

### 5. Open a failed request

See the steps that never appeared and the request's own log lines, including any stack trace.

![A failed request with its steps and stack trace](docs/images/5-failed-call.png)

### Using your own logs

Point a source at your files or Kafka topic. With Docker, mount their folder and use paths under `/logs`:

```sh
LOG_DIR=/var/log/order-api docker compose up -d --build
```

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

The form suggests a format and previews your latest lines. Common starting points:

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

A **flow** watch reports requests that don't finish. A **message** watch counts a message and the values inside it.

![A message watch showing matches over time](docs/images/6-message-watch.png)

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

### Options when creating and editing

- **Include logs already there:** on by default. Turn it off to watch only new entries.
- **Try on existing logs:** shows what the watch would find and saves nothing.
- **Editing the rules** starts the results fresh from new entries. Use **Read again from start** to apply the new rules to older logs.
- **Pause** keeps the position; **Resume** carries on from there.
- **Read again from start** clears the results. Results from logs that have since been deleted or expired are lost.

### Multiple watches

Each watch works independently. Three watches on one file read it three times, each with its own position, unfinished flows and results. Pausing, editing or rereading one doesn't affect the others, but work grows with each watch.

The search box on a watch page searches only that watch's saved results: flow IDs and log lines, or matched lines. It doesn't search log files, other watches or flows still in progress.

### Watch states

| Watch state | Meaning |
|---|---|
| Watching | Reading normally |
| Starting | Not read yet |
| Paused | Paused by you |
| No logs yet | Nothing to read so far |
| Format doesn't fit | Lines were found but none could be read |
| Can't read logs | A file or server error; the watch page shows it |

"Typical" is the median. "Slowest 5% take over" is the 95th percentile.

## Deployment

### Options

#### Command line

| Option | Default | Description |
|---|---|---|
| `--port <n>` | `7070` | Port for the web UI |
| `--host <name>` | `127.0.0.1` | Address to listen on |
| `--allow-host <names>` | | Extra host names the UI answers to, comma separated |
| `--data <file>` | `~/.watchman-la/watchman.db` | SQLite database file |
| `--db-url <url>` | | Use PostgreSQL or MySQL instead of SQLite |
| `--db-user <name>` | | User for that server |
| `--help` | | Show the options |

#### Environment variables

| Variable | Description |
|---|---|
| `WATCHMAN_ALLOWED_HOSTS` | Same as `--allow-host` |
| `WATCHMAN_DB_URL` | Same as `--db-url` |
| `WATCHMAN_DB_USER` | Same as `--db-user` |
| `WATCHMAN_DB_PASSWORD` | Database password. There is no command line option, so it doesn't show in the process list |

#### Settings in the UI

| Setting | Default | Range |
|---|---|---|
| Keep results for | 30 days | 1 to 3650 |
| Check logs every | 1000 ms | 200 to 60000 |

Retention counts from when a result was recorded. Old results are removed hourly.

### Database

All configuration and results are in one database, in tables starting with `wla_`.

**SQLite** is the default and needs no setup. To back it up while running:

```sh
sqlite3 ~/.watchman-la/watchman.db ".backup watchman-backup.db"
```

**PostgreSQL or MySQL:** create an empty database and a user that can create tables in it, then:

```sh
export WATCHMAN_DB_PASSWORD='...'
java -jar target/watchman-la.jar --db-url jdbc:postgresql://localhost:5432/watchman --db-user watchman
java -jar target/watchman-la.jar --db-url jdbc:mysql://localhost:3306/watchman --db-user watchman
```

- Only one watchmanLA can use a database at a time; a second one refuses to start.
- Switching databases starts empty. Nothing is copied from SQLite.
- If the server restarts, watchmanLA reconnects by itself.
- **MySQL with a self-signed certificate**, the default on a fresh server, refuses the login with a `caching_sha2_password` error. On a trusted network add `?sslMode=trust` to the URL. Across an untrusted one, use `?sslMode=verify-full&serverSslCert=/path/to/ca.pem`.

### Docker

| Task | Command |
|---|---|
| See the app's output | `docker compose logs -f watchman` |
| Stop (data is kept) | `docker compose --profile demo down` |
| Update | `git pull && docker compose up -d --build` |

**PostgreSQL.** Compose can start one for you:

```sh
export WATCHMAN_DB_URL=jdbc:postgresql://postgres:5432/watchman
export WATCHMAN_DB_USER=watchman
export WATCHMAN_DB_PASSWORD='choose-one'
docker compose --profile postgres up -d --build
```

For a PostgreSQL or MySQL server on your own machine, use `host.docker.internal` in place of `localhost` in the URL, and leave out the profile. The server must accept connections from Docker.

**Kafka.** Inside a container, `localhost` is the container itself. Use an address the container can reach, and make sure the broker advertises that same address.

**Reading log files.** The app runs as user `10001`. If your logs aren't readable by everyone, give it their group, for example by adding `group_add: ["4"]` under the `watchman` service (4 is `adm` on Debian and Ubuntu).

**Access from another machine.** The port is published on `127.0.0.1` only; read [Security](#security) before changing that.

### Linux service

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
- If you must share it, put it behind a reverse proxy that adds login and HTTPS. A proxy must send `Host: localhost`, or a name listed with `--allow-host`.
- Run it as a user that can read only the logs it needs.
- **Results contain log lines.** Protect the database as you protect the logs, and mind personal data in them.
- When listening on loopback, or when allowed hosts are set (as in the Docker image), requests with another `Host` name are refused. Requests that change anything must be `application/json`, which stops other websites from posting to it.

## Troubleshooting

| Problem | Try |
|---|---|
| `Port 7070 is already in use` | Start with `--port 7071` |
| Format doesn't fit | Open the source and compare the preview with a real line |
| Nothing found | Check capitals and spelling against a real message, then use **Try on existing logs** |
| Calls reported as stopped that did finish | Increase the time limit, or follow an ID if work changes threads |
| Lines "couldn't be placed in a flow" | Capture the followed ID in every message, or add it to the format |
| `Another watchmanLA is already using this database` | Stop the other copy, or use another database |
| `caching_sha2_password` error | See the MySQL note under [Storage](#database) |
| Kafka times out | Check the address from this machine, and that the broker's advertised address is reachable |

## Limitations and roadmap

Current limitations:

- No login and no alerts; unfinished flows appear in the UI and the app's output
- Kafka JSON records are not split into fields
- The list of flows doesn't show which instance ran each one; open a flow to see it
- A watch on new entries only says "Check the source" while it is simply waiting
- With captured IDs, the default failure message repeats the raw pattern, such as `order={orderId}`; set your own message

Ideas being considered: webhook alerts, "should appear by 2am" watches, JSON records, login, search across watches, sharing one read between watches, file storage and more queue types.

## Documentation and contributing

| Document | Contents |
|---|---|
| [Reference](docs/reference.md) | HTTP API, architecture and limits |
| [Contributing](CONTRIBUTING.md) | Setting up, tests and guidelines |
| [Test evidence](evidence/README.md) | Scenarios, sample logs and screenshots |

## License

[Apache 2.0](LICENSE).

The jar bundles libraries under their own licenses: Jackson, SQLite JDBC and Kafka clients (Apache 2.0, with their native compression libraries under their own terms), PostgreSQL JDBC (BSD 2-Clause), MariaDB Connector/J (LGPL 2.1, also used for MySQL) and SLF4J (MIT).
