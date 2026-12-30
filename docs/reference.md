# Reference

For scripting and for contributors. To install and use watchmanLA, see the [README](../README.md).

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

## Architecture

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

One background thread takes the watches in turn. Each watch has its own reader and engine. For files it reads at most about 8 MB per turn. Its read position is saved in the same transaction as its results, so after a crash it neither loses nor repeats anything, provided the unread logs still exist.

## Limits

| What | Limit |
|---|---|
| One entry, including its stack trace | About 64 KB |
| Lines kept per flow | 200, of 4 KB each |
| Line kept per match | 8 KB |
| Statistics on a watch page | Latest 5,000 results |
| Trying a watch without saving | 64 MB or 30 seconds |

Throughput has not been benchmarked.
