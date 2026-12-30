# Marcus Harness — setup

The Harness is Marcus's full agent loop (`POST /api/agent/run`): plan → tools → verify → answer,
with Claude / OpenAI / Hugging Face and automatic fallback between them.

## Vercel → Project → Settings → Environment Variables

Models (set at least one pair; keys stay on Vercel, never in the app or repo):

| Name | Example |
| --- | --- |
| `ANTHROPIC_API_KEY` | your Anthropic key |
| `ANTHROPIC_MODEL` | a Claude model ID from your Anthropic console |
| `OPENAI_API_KEY` | your OpenAI key |
| `OPENAI_MODEL` | an OpenAI model ID from your OpenAI dashboard |
| `HF_TOKEN` | your Hugging Face token (optional) |
| `HF_MODEL` | e.g. a tool-calling model on HF Inference Providers (optional) |
| `JARVIS_AGENT_PROVIDERS` | order, default `anthropic,openai,huggingface` |

Spending guard (remote calls are blocked until these are set):

| Name | Suggested |
| --- | --- |
| `JARVIS_REMOTE_LLM_ENABLED` | `true` |
| `JARVIS_REMOTE_REQUEST_LIMIT_DAY` / `_MONTH` | `100` / `1000` |
| `JARVIS_REMOTE_TOKEN_LIMIT_DAY` / `_MONTH` | `250000` / `2000000` |
| `JARVIS_REMOTE_USD_LIMIT_REQUEST` / `_DAY` / `_MONTH` | `1` / `5` / `50` |

Cost caps use the price table in `src/llm/models.mjs`; a model missing from it is counted as $0,
so add its price there for the USD caps to bite. Redeploy after changing variables.
Check: `GET /api/agent/harness/status` (the app's Settings shows it too).
