import test from "node:test";
import assert from "node:assert/strict";
import { runNotionSkill, notionConfig, clearPendingNotion } from "../src/skills/notion-skills.mjs";

const json = (status, body) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const env = { NOTION_TOKEN: "secret_notion", NOTION_INBOX_PAGE_ID: "11111111222233334444555555555555" };

test("notes are confirmed before they are appended", async () => {
  clearPendingNotion();
  const calls = [];
  const fetchImpl = async (url, options = {}) => {
    calls.push({ url, method: options.method || "GET", body: options.body ? JSON.parse(options.body) : null });
    return json(200, {});
  };
  const asked = await runNotionSkill("notion note kal APK test karna hai", { env, fetchImpl });
  assert.match(asked.summary, /note add karunga/);
  assert.equal(calls.length, 0, "nothing is written before the confirmation");
  const done = await runNotionSkill("haan", { env, fetchImpl });
  assert.match(done.summary, /note add ho gaya/i);
  assert.match(calls[0].url, /\/blocks\/11111111-2222-3333-4444-555555555555|\/blocks\/11111111222233334444555555555555/);
  const text = calls[0].body.children[0].bulleted_list_item.rich_text[0].text.content;
  assert.match(text, /kal APK test karna hai/);
});

test("search lists titles and hides the token", async () => {
  const fetchImpl = async () => json(200, {
    results: [{ object: "page", id: "abc-123", title: [{ plain_text: "Marcus Inbox" }] }]
  });
  const out = await runNotionSkill("notion search marcus", { env, fetchImpl });
  assert.match(out.summary, /Marcus Inbox/);
  assert.doesNotMatch(JSON.stringify(out), /secret_notion/);
});

test("a page that the integration cannot see is explained as a share problem", async () => {
  const fetchImpl = async () => json(404, { message: "Could not find block" });
  const out = await runNotionSkill("notion padho some-page-id", { env, fetchImpl });
  assert.equal(out.ok, false);
  assert.match(out.summary, /share nahi hai/);
});

test("missing token and unrelated text", async () => {
  const missing = await runNotionSkill("notion search x", { env: {}, fetchImpl: async () => json(200, {}) });
  assert.equal(missing.ok, false);
  assert.match(missing.summary, /NOTION_TOKEN/);
  assert.equal(await runNotionSkill("awaz band karo", { env }), null);
  assert.deepEqual(notionConfig({}), { token: "", inbox: "", tasks: "" });
});

test("tasks go to the configured database with its real title property", async () => {
  clearPendingNotion();
  const taskEnv = { ...env, NOTION_TASK_DB_ID: "99999999888888887777777777777777" };
  const calls = [];
  const fetchImpl = async (url, options = {}) => {
    calls.push({ url, method: options.method || "GET", body: options.body ? JSON.parse(options.body) : null });
    if (/\/databases\//.test(String(url))) {
      return json(200, { properties: { Task: { type: "title" }, Done: { type: "checkbox" } } });
    }
    return json(200, { id: "page-new" });
  };
  const asked = await runNotionSkill("notion task wake beep fix", { env: taskEnv, fetchImpl });
  assert.match(asked.summary, /Task banaunga/);
  const done = await runNotionSkill("haan", { env: taskEnv, fetchImpl });
  assert.match(done.summary, /Task add ho gaya/);
  const created = calls.find((call) => call.method === "POST" && /\/pages$/.test(call.url));
  assert.ok(created.body.properties.Task, "uses the database's own title property");
});
