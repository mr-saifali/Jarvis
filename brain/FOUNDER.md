# Marcus Solo Founder / Developer Pack (v4.3.0)

Deterministic, offline-first command center for a multitasking solo founder —
no API key or model call needed. Everything runs on the phone and syncs to the
Brain board when paired.

## One-line quick capture (say it while walking)
Prefix any thought with a type tag:

| Say / type | Stored as | Extra |
| --- | --- | --- |
| `todo: ...` / `task: ...` | todo | due hints parsed, optional reminder |
| `followup: Ravi ko quote bhejna kal shaam 6` | followup | person + due time + reminder |
| `bug: checkout pe 500 aaya` | bug | device + Android version appended |
| `idea: voice onboarding #ai` | idea | `#tags` extracted |
| `decision: ...`, `lead: ...`, `invoice: ...`, `meeting: ...`, `note: ...` | matching type | — |

Hinglish due hints: `aaj`, `kal`, `parso`, `next week`, `3 din baad`,
`in 30 min`, `kal shaam 6`, `subah 9 baje` (IST). "kal" alone defaults to 6 PM.

## Close the loop
- `founder board` / `mera board` / `aaj ka plan` → overdue, due today, backlog, top 3 next actions.
- `done: <id ya text>` / `mark done: ...` → mark an open item complete.
- `shaam ka review` / `founder wrap` / `standup` → completed today, still open, focus sessions, tomorrow's first step.

## Focus / Deep Work
- `focus mode 90` or `deep work 45` (default 45 min, capped 5–180) → DND on + busy auto-reply + WorkManager timer; auto-ends with DND off, auto-reply stopped, and a list of who messaged while away.
- `focus status`, `focus band karo`.
- Honest receipt if Android refuses the DND change.

## Brain API & Harness tools (paired device auth)
- `GET /api/founder/brief?mode=today|wrap`, `GET /api/founder/board`
- `POST /api/founder/capture` `{text,type}`, `POST /api/founder/capture/:id/done`
- Harness server tools: `founder_capture`, `founder_board`, `founder_done`
- Table: `jarvis_capture_items` (see `supabase/schema.sql`); local fallback in `brain/data/db.json`.

## Laptop-free founder + developer workflow
Everything below works from the phone alone — Marcus talks to the Brain, so you
never need to open a laptop:

- `founder board`, `todo: ...`, `focus mode 90`, `shaam ka review` — all
  deterministic and offline-first on the phone.
- Agent prompts like `"repo me auth bug dhoondo aur fix ka command sandbox me
  chala ke dikhao"` use `code_search` (read-only, Allow prompt) and
  `dev_sandbox` (ephemeral Docker command, Allow prompt) — no laptop required.
- Persistent goals (`agent goal: ...`, `goal resume karo`) checkpoint on the
  Brain so multi-step work continues across phone sessions.
- Browser Inspect: open the globe → **Code / Inspect** button → Elements,
  Console, JS Eval or HTML → **"Marcus ko bhej"**; then say `"inspect report
  dekho"` and Marcus reads it via `browser_inspect`.

## Honest limits
Reminders use WorkManager and are approximate; Doze can delay them. Focus mode
turns DND off at the end rather than restoring an earlier custom DND schedule —
check phone settings if you had a custom rule. Board data lives in your own
Supabase / local store, not with any third-party AI provider.
