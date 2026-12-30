# Contributing to watchmanLA

Thanks for helping. Bug reports, log formats that don't parse, documentation fixes and code are all welcome.

## Reporting a bug

Open an [issue](https://github.com/irshad350/watchmanLA/issues) with:

- what you did, what you expected and what happened
- the log format and the watch settings
- a few log lines that show the problem
- your Java version, operating system and database

**Remove passwords, tokens, hostnames and personal data from anything you paste.** Issues are public, and logs often contain them.

For a security problem, don't post the details. Open an issue asking for a private way to report it.

## Before you write code

For anything larger than a small fix, open an issue first so we can agree on the approach.

## Setting up

You need Java 21 or newer. Maven comes from the wrapper.

```sh
git clone https://github.com/irshad350/watchmanLA.git
cd watchmanLA
./mvnw package
java -jar target/watchman-la.jar --data ./dev.db
```

`java examples/DemoLog.java demo.log` writes sample logs to watch. The UI is plain JavaScript in `src/main/resources/ui`; rebuild to see changes.

## Project layout

| Path | Contents |
|---|---|
| `src/main/java/.../parse` | Log formats, timestamps, message patterns |
| `src/main/java/.../read` | Readers for files and Kafka |
| `src/main/java/.../engine` | Flow and message matching |
| `src/main/java/.../store` | Database access and schema |
| `src/main/java/.../web` | HTTP API |
| `evidence/` | Scenarios, sample logs, results and screenshots |

## Tests

```sh
./mvnw test
```

This uses SQLite and skips Kafka. If you change storage or Kafka code, run against real servers too:

```sh
export WATCHMAN_TEST_KAFKA=localhost:9092
export WATCHMAN_TEST_DB_URL=jdbc:postgresql://localhost:5432/watchman_test
export WATCHMAN_TEST_DB_USER=watchman
export WATCHMAN_TEST_DB_PASSWORD=...
./mvnw test
```

**The tests drop the `wla_` tables in that database.** Never point them at one you care about.

To add an end-to-end scenario, edit `evidence/make_scenarios.py`, run it, and run `./mvnw test`. See [evidence/README.md](evidence/README.md) for retaking screenshots.

## Guidelines

- Keep a pull request to one change.
- Add a test that fails without it.
- Follow the style of the surrounding code; comments explain why, not what.
- SQL must work on SQLite, PostgreSQL and MySQL. Schema changes need an upgrade step in `Database` so existing data survives.
- Put log content into the page as text, never as HTML.
- Explain any new dependency. Its license must be compatible with releasing under Apache 2.0.
- Update the README when behaviour changes.

A new kind of source implements `SourceReader` and is registered in `Sources`. It also needs a source type, form fields and tests.

## License

By contributing, you agree that your contribution is licensed under [Apache 2.0](LICENSE).
