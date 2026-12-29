# voya-assistant

A conversational agent with web search, built with the [Mistral Agents SDK](https://docs.mistral.ai/studio/agents/overview). The agent is in `main.py`: model `ministral-8b-latest`, Mistral's built-in `web_search` connector (`agents.pattern.connector.WebSearch()`) for searching and reading pages, no custom tools and no secrets. It answers generic and specific questions, investigates recent facts on the web, cites sources, and keeps the conversation context for follow-ups.

Once deployed, chat with it from [Vibe Code Web](https://chat.mistral.ai/managed-agents/voya-assistant) or from the terminal with `agents chat voya-assistant`; programs can load it by name with `agents.Agent.load_from(agent_name="voya-assistant")`.

`voya-assistant` is the agent name, not proof of its REST `agent_id` or deployed revision. For Voya Android, copy the actual ID shown by Mistral Studio into **Configurazione Mistral → ID agent per ricerche web**; do not assume that the name is accepted by `POST /v1/conversations`. The setup test starts a real, fixed-input conversation and can invoke web tools and consume API usage.

Set `MISTRAL_API_KEY` in `.env`, with a key from Studio's [API keys](https://console.mistral.ai/api-keys)
page, unless `agents init` already did. `.env` is git-ignored: never commit it. If you export
`MISTRAL_API_KEY` in your shell instead, it takes precedence over `.env`. Then:

```bash
uv run --env-file .env agents info     # show what the CLI loads
uv run --env-file .env agents chat     # chat with the agent in this process
uv run --env-file .env agents serve    # run it as a durable worker
uv run --env-file .env agents deploy   # deploy it as a managed agent
```

`agents deploy` builds the commit you pushed: the project must be in a GitHub repository, and the
GitHub Connector must be enabled on your Mistral account in Studio.
