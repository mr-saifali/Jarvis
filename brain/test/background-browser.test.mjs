import test from "node:test";
import assert from "node:assert/strict";
import { PHONE_TOOLS, PHONE_TOOL_NAMES, ALL_TOOLS } from "../src/harness/tools.mjs";
import { runHarness } from "../src/harness/index.mjs";
import { verifyReply } from "../src/harness/verify.mjs";

const BROWSER_TOOLS = [
  "browser_navigate", "browser_wait", "browser_read_dom", "browser_click",
  "browser_fill", "browser_press", "browser_select", "browser_check",
  "browser_hover", "browser_scroll", "browser_page_text", "browser_find",
  "browser_extract", "browser_back", "browser_forward", "browser_reload",
  "browser_tabs", "browser_show", "browser_hide",
  "browser_tasks", "browser_checkpoint", "browser_research", "browser_visual", "browser_handoff",
  "github_status", "github_push", "github_pr", "github_merge", "deck_list", "deck_add", "deck_refresh",
  "browser_workflow", "browser_windows"
];

test("full human-like background browser toolset is exposed to the agent", () => {
  for (const name of BROWSER_TOOLS) assert.ok(PHONE_TOOL_NAMES.has(name), `missing ${name}`);
  assert.equal(PHONE_TOOLS.length, 61);
  assert.equal(ALL_TOOLS.length, 79);
  assert.equal(PHONE_TOOLS.find((t) => t.name === "browser_navigate").parameters.properties.show.type, "boolean");
  assert.ok(PHONE_TOOLS.find((t) => t.name === "browser_click").parameters.properties.selector);
  assert.ok(PHONE_TOOLS.find((t) => t.name === "browser_click").parameters.properties.text);
  assert.ok(PHONE_TOOLS.find((t) => t.name === "browser_tabs").parameters.properties.tab_id);
  assert.ok(PHONE_TOOLS.find((t) => t.name === "browser_navigate").parameters.properties.task_id);
  assert.ok(PHONE_TOOLS.find((t) => t.name === "browser_tasks").parameters.required.includes("action"));
  assert.ok(PHONE_TOOLS.find((t) => t.name === "browser_research").parameters.properties.urls);
});

test("agent drives the background browser like a human and verifies before answering", async () => {
  const realFetch = globalThis.fetch;
  const sequence = [
    { name: "browser_navigate", args: { url: "https://example.com" } },
    { name: "browser_wait", args: { ms: 3000 } },
    { name: "browser_read_dom", args: {} },
    { name: "browser_click", args: { index: 3, label: "Search button" } },
    { name: "browser_page_text", args: {} }
  ];
  let step = 0;
  globalThis.fetch = async (_url, opts) => {
    JSON.parse(opts.body);
    if (step >= sequence.length) {
      return Response.json({
        choices: [{ message: { content: "Page par 'Order confirm' dikha aur maine button click kiya; ab status verify ho gaya." } }],
        usage: { prompt_tokens: 30, completion_tokens: 18 }
      });
    }
    const next = sequence[step];
    step++;
    return Response.json({
      choices: [{ message: { content: "", tool_calls: [{ id: `b${step}`, type: "function", function: { name: next.name, arguments: JSON.stringify(next.args) } }] } }],
      usage: { prompt_tokens: 30, completion_tokens: 12 }
    });
  };
  try {
    const env = {
      JARVIS_REMOTE_LLM_ENABLED: "true",
      JARVIS_REMOTE_REQUEST_LIMIT_DAY: "100", JARVIS_REMOTE_REQUEST_LIMIT_MONTH: "1000",
      JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000", JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
      JARVIS_REMOTE_USD_LIMIT_REQUEST: "1", JARVIS_REMOTE_USD_LIMIT_DAY: "5", JARVIS_REMOTE_USD_LIMIT_MONTH: "50",
      JARVIS_SPENDING_LEDGER_PATH: `/tmp/bg-browser-ledger-${Date.now()}.json`,
      JARVIS_AGENT_PRESET: "codex", OPENAI_API_KEY: "k"
    };
    const store = {};
    let r = await runHarness({ goal: "background me example.com kholo aur search karo", store, env });
    const called = [];
    for (let i = 0; i < 12 && r.status !== "done"; i++) {
      assert.equal(r.status, "phone", `expected phone step, got ${r.status}`);
      for (const c of r.calls) {
        called.push(c.name);
        const output = {
          browser_navigate: "Loading https://example.com in Marcus's background browser (screen free).",
          browser_wait: "Page load complete: https://example.com",
          browser_read_dom: "URL: https://example.com\nElements (5):\n#3 button Search",
          browser_click: "Clicked Search button (click). Call browser_page_text to verify.",
          browser_page_text: "URL: https://example.com\nText: Order confirm"
        }[c.name] || "ok";
        r = await runHarness({ transcript: r.transcript, state: r.state, toolResults: [{ id: c.id, name: c.name, output }], store, env });
      }
    }
    assert.equal(r.status, "done");
    assert.deepEqual(called, sequence.map((s) => s.name));
    assert.equal(r.verification.ok, true);
  } finally { globalThis.fetch = realFetch; }
});

test("unverified browser action claim is honestly flagged", () => {
  const r = verifyReply({
    reply: "Maine button click kiya aur form submit ho gaya.",
    transcript: [{ role: "assistant", calls: [{ id: "x", name: "browser_navigate", args: {} }] }, { role: "tool", results: [{ id: "x", name: "browser_navigate", output: "Loading..." }] }]
  });
  assert.ok(r.issues.includes("unverified_click"));
});
