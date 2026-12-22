import test from "node:test";
import assert from "node:assert/strict";
import { SupabaseRestStore } from "../src/store.mjs";

test("an unknown column is dropped and the command is still written", async (t) => {
  const store = new SupabaseRestStore("https://example.supabase.co", "service-key");
  const bodies = [];
  t.mock.method(globalThis, "fetch", async (_url, options) => {
    const body = options.body ? JSON.parse(options.body) : null;
    bodies.push(body);
    if (body && Object.hasOwn(body, "verification")) {
      return new Response(JSON.stringify({
        code: "PGRST204",
        message: "Could not find the 'verification' column of 'jarvis_commands' in the schema cache"
      }), { status: 400, headers: { "Content-Type": "application/json" } });
    }
    return new Response(JSON.stringify([{ id: body.id, status: body.status }]), {
      status: 201,
      headers: { "Content-Type": "application/json" }
    });
  });
  const created = await store.createCommand({
    id: "cmd_1",
    prompt: "torch on karo",
    status: "queued",
    actions: [],
    verification: { checks: [], verified: 0, failed: 0, unverifiable: 0, ok: false }
  });
  assert.equal(created.id, "cmd_1");
  assert.equal(bodies.length, 2);
  assert.equal(bodies[0].verification !== undefined, true);
  assert.equal(bodies[1].verification, undefined);
  assert.equal(bodies[1].prompt, "torch on karo");
});

test("other Supabase errors still fail loudly", async (t) => {
  const store = new SupabaseRestStore("https://example.supabase.co", "service-key");
  t.mock.method(globalThis, "fetch", async () => new Response(JSON.stringify({ message: "permission denied" }), { status: 403 }));
  await assert.rejects(store.createCommand({ id: "cmd_2", prompt: "x" }), /Supabase POST jarvis_commands failed \(403\)/);
});
