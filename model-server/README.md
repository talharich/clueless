# Model server

A small Python server that runs the vision models. The Java system calls it over HTTP. All decisions stay in Java; this server only answers what is in an image.

## Planned endpoints

| Endpoint | Input | Returns | Used by |
| --- | --- | --- | --- |
| `POST /read-signs` | image | text found, its script, confidence | `TextAgent` |
| `POST /looks-like` | image | a score per province, plus terrain and building tags | `LooksLikeAgent` |
| `POST /private-house` | image | private home yes or no, confidence | `PrivacyGate` |
| `GET /health` | none | server is up | startup check |

API keys for any outside service go in a local `.env` file, which is never committed.
