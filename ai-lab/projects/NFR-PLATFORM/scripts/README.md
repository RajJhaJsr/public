# Development utilities

Run commands from the repository root. Python 3 uses only its standard library.

| Command | Purpose |
|---|---|
| `python scripts/dev-env.py` | Generate private local secrets and scoped demo tokens into `.env`. |
| `python scripts/dev-env.py --refresh` | Renew one-hour tokens without changing the database password or signing secret. Recreate the review container to reload its fixed local MCP token. |
| `python scripts/demo.py` | Call the localhost payment and review APIs, approve the simulated refund with a different identity, inspect audit integrity and record feedback. |
| `python scripts/load.py --requests 20 --concurrency 4` | Measure local API admission latency and rejection rates. It does not measure model quality or end-to-end completion latency. |

The demo utilities intentionally use localhost and the simulator fixture records. Use the documented API and your own identity provider for a real deployment.
