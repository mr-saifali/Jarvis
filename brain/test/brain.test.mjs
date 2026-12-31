import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import fs from "node:fs";
import { planDeterministic } from "../src/planner.mjs";
import { matchesCron, isTaskDue, matchesRuleCondition } from "../src/scheduler.mjs";
import { LocalJsonStore, SupabaseRestStore } from "../src/store.mjs";
import { createApiHandler } from "../api/index.mjs";
import { executeActionsForDevice } from "../src/engine.mjs";

process.env.JARVIS_OPERATOR_TOKEN = "test-operator";
process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({"pixel-real":"test-device"});

function invokeHandler(handler, { method = "GET", url = "/api/health", headers = {authorization:"Bearer test-operator"}, body = null }) {
  return new Promise((resolve, reject) => {
    const payload = body !== null ? JSON.stringify(body) : "";
    const req = {
      method,
      url,
      headers: {
        "content-type": "application/json",
        ...headers
      },
      body: body ?? undefined,
      async *[Symbol.asyncIterator]() {
        if (payload) yield Buffer.from(payload);
      }
    };

    const resHeaders = {};
    const chunks = [];
    const res = {
      statusCode: 200,
      setHeader(k, v) {
        resHeaders[k.toLowerCase()] = v;
      },
      end(chunk) {
        if (chunk) chunks.push(typeof chunk === "string" ? Buffer.from(chunk) : chunk);
        const text = Buffer.concat(chunks).toString("utf8");
        try {
          resolve({ status: this.statusCode, headers: resHeaders, data: text ? JSON.parse(text) : null });
        } catch (err) {
          reject(err);
        }
      }
    };

    Promise.resolve(handler(req, res)).catch(reject);
  });
}

test("Planner parses WhatsApp message, cron, delay, and event rule", () => {
  const msgPlan = planDeterministic("Open WhatsApp and message Mom that I will be home in 15 minutes");
  assert.equal(msgPlan.kind, "command");
  assert.equal(msgPlan.actions[0].type, "open_app");
  assert.equal(msgPlan.actions[1].type, "send_message");
  assert.equal(msgPlan.actions[1].recipient, "Mom");

  const delayPlan = planDeterministic("In 20 seconds turn off Do Not Disturb and notify me Ready for focus");
  assert.equal(delayPlan.kind, "schedule");
  assert.equal(delayPlan.schedule.schedule_type, "once");
  assert.equal(delayPlan.actions.length, 2);

  const cronPlan = planDeterministic("Every weekday at 8:30 AM summarize unread notifications and save to Notion");
  assert.equal(cronPlan.kind, "schedule");
  assert.equal(cronPlan.schedule.cron_expr, "30 8 * * 1-5");

  const rulePlan = planDeterministic("When I get a WhatsApp message from Mom, auto-reply In a meeting, will call soon");
  assert.equal(rulePlan.kind, "rule");
  assert.equal(rulePlan.rule.event_type, "notification");
  assert.equal(rulePlan.rule.condition.app, "WhatsApp");
  assert.equal(rulePlan.rule.condition.sender, "Mom");

  assert.equal(planDeterministic("Turn on flashlight").actions[0].type, "set_flashlight");
  assert.equal(planDeterministic("Set volume to 75%").actions[0].type, "set_volume");
  assert.equal(planDeterministic("Next song").actions[0].type, "media_control");
  assert.equal(planDeterministic("Say Good morning sir").actions[0].type, "speak_tts");
  assert.equal(planDeterministic("Ring my phone").actions[0].type, "ring_phone");
  assert.equal(planDeterministic("Take a screenshot").actions[0].type, "take_screenshot");
  assert.equal(planDeterministic("Take a photo").actions[0].type, "take_photo");
  assert.equal(planDeterministic("ek photo lo").actions[0].camera, "front");
  assert.equal(planDeterministic("click a photo from back camera").actions[0].camera, "back");
  assert.equal(planDeterministic("back camera se photo lo").actions[0].camera, "back");
  assert.equal(planDeterministic("photo bhejo").actions.some((a) => a.type === "take_photo"), false);
  assert.equal(planDeterministic("photo dikhao").actions.some((a) => a.type === "take_photo"), false);
  assert.equal(planDeterministic("Set a timer for 5 minutes").actions[0].type, "set_timer");
  assert.equal(planDeterministic("Navigate to Patna Junction").actions[0].type, "navigate_maps");
  assert.equal(planDeterministic("Play Believer on YouTube").actions[0].type, "play_youtube");
  assert.equal(planDeterministic("Copy hello123 to clipboard").actions[0].type, "copy_clipboard");
});

test("Scheduler evaluates cron expressions and event rules accurately", () => {
  // 2026-11-20 is Friday; 03:00 UTC == 08:30 Asia/Kolkata
  const fridayMorningIST = new Date("2026-11-20T03:00:00.000Z");
  assert.equal(matchesCron("30 8 * * 1-5", fridayMorningIST, "Asia/Kolkata"), true);
  assert.equal(matchesCron("31 8 * * 1-5", fridayMorningIST, "Asia/Kolkata"), false);

  const dueOnce = isTaskDue(
    {
      enabled: true,
      schedule_type: "once",
      run_at: "2026-11-20T02:59:00.000Z",
      last_run_at: null
    },
    fridayMorningIST
  );
  assert.equal(dueOnce, true);

  assert.equal(
    matchesRuleCondition(
      { enabled: true, event_type: "telemetry", condition: { battery_lt: 20 }, cooldown_seconds: 60 },
      "telemetry",
      { battery: 15 }
    ),
    true
  );
});

test("API works end-to-end with LocalJsonStore including approval and simulator lock", async () => {
  const tmpFile = path.join(os.tmpdir(), `marcus-test-${Date.now()}.json`);
  const store = new LocalJsonStore(tmpFile);
  const handler = createApiHandler(() => store);

  try {
    const health = await invokeHandler(handler, { method: "GET", url: "/api/health" });
    assert.equal(health.status, 200);
    assert.equal(health.data.ok, true);
    assert.equal(health.data.service, "jarvis-brain");
    assert.equal(health.data.marcusX, true);
    assert.equal("jarvisX" in health.data, false);

    // Sensitive command awaits approval
    const cmdRes = await invokeHandler(handler, {
      method: "POST",
      url: "/api/command",
      body: { prompt: "Open WhatsApp and message Mom that I am arriving", deviceId: "sim-pixel-9" }
    });
    assert.equal(cmdRes.status, 200);
    assert.equal(cmdRes.data.command.status, "awaiting_approval");

    // Approve it
    const approveRes = await invokeHandler(handler, {
      method: "POST",
      url: `/api/commands/${cmdRes.data.command.id}/approve`
    });
    assert.equal(approveRes.status, 200);
    assert.equal(approveRes.data.command.status, "completed");

    // Lock simulator and try UI command -> blocked UI steps
    await invokeHandler(handler, {
      method: "POST",
      url: "/api/devices/sim-pixel-9/telemetry",
      body: { locked: true }
    });
    const lockedCmd = await invokeHandler(handler, {
      method: "POST",
      url: "/api/command",
      body: { prompt: "Open Spotify", deviceId: "sim-pixel-9" }
    });
    assert.equal(lockedCmd.status, 200);
    assert.equal(lockedCmd.data.command.actions[0].status, "blocked");
  } finally {
    if (fs.existsSync(tmpFile)) fs.unlinkSync(tmpFile);
  }
});

test("API authenticates real Android devices via pairing token", async () => {
  const tmpFile = path.join(os.tmpdir(), `marcus-auth-${Date.now()}.json`);
  const store = new LocalJsonStore(tmpFile);
  const handler = createApiHandler(() => store);

  try {
    const bad = await invokeHandler(handler, {
      method: "POST",
      url: "/api/devices/register",
      headers: { "x-jarvis-token": "wrong-token" },
      body: { deviceId: "pixel-real", name: "Pixel" }
    });
    assert.equal(bad.status, 401);

    const good = await invokeHandler(handler, {
      method: "POST",
      url: "/api/devices/register",
      headers: { "x-jarvis-token": "test-device" },
      body: { deviceId: "pixel-real", name: "Pixel Real", telemetry: { battery: 91 } }
    });
    assert.equal(good.status, 200);
    assert.equal(good.data.device.id, "pixel-real");
  } finally {
    if (fs.existsSync(tmpFile)) fs.unlinkSync(tmpFile);
  }
});

test("API works against mocked Supabase PostgREST backend", async () => {
  const tables = {
    jarvis_settings: [
      {
        id: "default",
        pairing_token: "test-device",
        confirm_sensitive_actions: true,
        timezone: "Asia/Kolkata",
        llm_config: { enabled: false, model: "gpt-4o-mini", baseUrl: "", apiKey: "" }
      }
    ],
    jarvis_devices: [],
    jarvis_commands: [],
    jarvis_scheduled_tasks: [],
    jarvis_event_rules: [],
    jarvis_notifications: [],
    jarvis_cloud_vault: [],
    jarvis_logs: []
  };

  const mockServer = http.createServer(async (req, res) => {
    const u = new URL(req.url, "http://127.0.0.1");
    const table = u.pathname.replace(/^\/rest\/v1\//, "");
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const body = chunks.length ? JSON.parse(Buffer.concat(chunks).toString("utf8")) : null;

    res.setHeader("Content-Type", "application/json");
    if (!tables[table]) {
      res.statusCode = 404;
      return res.end(JSON.stringify({ message: "Table not found" }));
    }

    if (req.method === "GET") {
      return res.end(JSON.stringify(tables[table]));
    }
    if (req.method === "POST") {
      const row = { created_at: new Date().toISOString(), ...body };
      const idx = tables[table].findIndex((r) => r.id && r.id === row.id);
      if (idx >= 0) tables[table][idx] = { ...tables[table][idx], ...row };
      else tables[table].push(row);
      return res.end(JSON.stringify([row]));
    }
    if (req.method === "PATCH") {
      const idFilter = u.searchParams.get("id")?.replace(/^eq\./, "");
      const idx = tables[table].findIndex((r) => r.id === idFilter);
      if (idx >= 0) tables[table][idx] = { ...tables[table][idx], ...body };
      return res.end(JSON.stringify(idx >= 0 ? [tables[table][idx]] : []));
    }
    res.end(JSON.stringify([]));
  });

  await new Promise((r) => mockServer.listen(0, "127.0.0.1", r));
  const port = mockServer.address().port;

  try {
    const supaStore = new SupabaseRestStore(`http://127.0.0.1:${port}`, "mock-service-key");
    const handler = createApiHandler(() => supaStore);

    const h = await invokeHandler(handler, { method: "GET", url: "/api/health" });
    assert.equal(h.status, 200);

    const s = await invokeHandler(handler, { method: "GET", url: "/api/state" });
    assert.equal(s.status, 200);
    assert.equal(s.data.devices[0].id, "sim-pixel-9");

    const c = await invokeHandler(handler, {
      method: "POST",
      url: "/api/command",
      body: { prompt: "Turn on Do Not Disturb and set brightness to 30%", deviceId: "sim-pixel-9" }
    });
    assert.equal(c.status, 200);
    assert.equal(c.data.command.status, "completed");
  } finally {
    mockServer.close();
  }
});

test("Operator and device boundaries; concurrent polls and retried acknowledgements", async t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-boundary-"));
  t.after(() => fs.rmSync(dir, {recursive:true, force:true}));
  const store = new LocalJsonStore(path.join(dir, "db"));
  const handler = createApiHandler(() => store);
  const call = (url, headers, body) => invokeHandler(handler, {url, headers, body, method: body ? "POST" : "GET"});
  const device = {"x-jarvis-token":"test-device"};
  for (const [url, body] of [["/api/state"], ["/api/settings", {}], ["/api/command", {}], ["/api/commands/c/approve", {}], ["/api/notifications", {fromSimulator:true}]]) {
    assert.equal((await call(url, {}, body)).status, 401);
  }
  assert.equal((await call("/api/state", device)).status, 401);
  assert.equal((await call("/api/commands/poll?deviceId=other", device)).status, 401);
  assert.equal((await call("/api/notifications", device, {fromSimulator:true})).status, 401);
  const state = await call("/api/state", {authorization:"Bearer test-operator"});
  assert.equal("pairing_token" in state.data.settings, false);
  await store.createCommand({id:"foreign", device_id:"other", status:"executing"});
  const doneReceipt = [{type:"set_dnd", status:"done", receiptSource:"android"}];
  const ack = (commandId, actions = []) => call("/api/commands/ack", device, {
    commandId,
    status:"completed",
    resultMessage:"Android test acknowledgement; no external effect was independently verified.",
    actions
  });
  assert.equal((await ack("foreign")).status, 401);
  await store.createCommand({
    id:"owned", device_id:"pixel-real", status:"queued",
    actions:[{type:"set_dnd", status:"queued"}]
  });
  assert.equal((await ack("owned", doneReceipt)).status, 409);
  const poll = () => call("/api/commands/poll?deviceId=pixel-real", device);
  const results = await Promise.all([poll(), poll()]);
  assert.deepEqual(results.flatMap(x => x.data.commands.map(c => c.id)), ["owned"]);
  assert.equal((await ack("owned", doneReceipt)).status, 200);
  assert.equal((await ack("owned", doneReceipt)).status, 200);
  assert.deepEqual((await poll()).data.commands, []);
});

test("Completed acknowledgements cannot contradict Android action receipts", async t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-ack-receipt-"));
  t.after(() => fs.rmSync(dir, {recursive:true, force:true}));
  const store = new LocalJsonStore(path.join(dir, "db"));
  const handler = createApiHandler(() => store);
  await store.createCommand({
    id:"receipt-command", device_id:"pixel-real", status:"executing",
    actions:[{type:"set_dnd", status:"executing"}]
  });
  const call = (status, receiptSource = "android") => invokeHandler(handler, {
    method:"POST",
    url:"/api/commands/ack",
    headers:{"x-jarvis-token":"test-device"},
    body:{
      commandId:"receipt-command",
      status,
      resultMessage:"Android accepted 0/1 steps; one was blocked. External effects were not verified.",
      actions:[{type:"set_dnd", status:"blocked", receiptSource}]
    }
  });
  for (const source of ["android", "brain"]) {
    const contradictory = await call("completed", source);
    assert.equal(contradictory.status, 400);
    assert.equal((await store.getCommand("receipt-command")).status, "executing");
  }
  const honestFailure = await call("failed");
  assert.equal(honestFailure.status, 200);
  assert.equal(honestFailure.data.command.status, "failed");
  assert.equal(honestFailure.data.command.actions[0].status, "blocked");

  await store.createCommand({id:"empty-receipt", device_id:"pixel-real", status:"executing", actions:[]});
  const missingDetail = await invokeHandler(handler, {
    method:"POST", url:"/api/commands/ack", headers:{"x-jarvis-token":"test-device"},
    body:{
      commandId:"empty-receipt", status:"completed",
      resultMessage:"Android reported completion without action receipts.",
      actions:[]
    }
  });
  assert.equal(missingDetail.status, 400);
  assert.equal((await store.getCommand("empty-receipt")).status, "executing");

  await store.createCommand({
    id:"partial-receipt", device_id:"pixel-real", status:"executing",
    actions:[{type:"set_dnd"}, {type:"set_brightness"}]
  });
  const partial = await invokeHandler(handler, {
    method:"POST", url:"/api/commands/ack", headers:{"x-jarvis-token":"test-device"},
    body:{
      commandId:"partial-receipt", status:"completed",
      resultMessage:"Android reported only one of two receipts.",
      actions:[{type:"set_dnd", status:"done", receiptSource:"android"}]
    }
  });
  assert.equal(partial.status, 400);
  assert.equal((await store.getCommand("partial-receipt")).status, "executing");
});

test("Deletion actions stay on the explicit sensitive-action approval path", async () => {
  const {isSensitiveAction, planHasSensitiveActions} = await import("../src/planner.mjs");
  for (const type of ["delete_memory", "delete_file", "delete_vault_entry"]) {
    assert.equal(isSensitiveAction({type}), true);
  }
  assert.equal(planHasSensitiveActions([{type:"set_dnd"}, {type:"delete_memory"}]), true);
});

test("Concurrent ticks claim one overdue occurrence and sensitive automations await approval", async t => {
  const {tickScheduler, evaluateRules} = await import("../src/engine.mjs");
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-tick-"));
  t.after(() => fs.rmSync(dir, {recursive:true, force:true}));
  const store = new LocalJsonStore(path.join(dir, "db"));
  const automation = {name:"Message", actions:[{type:"send_message"}], target_device_id:"sim-pixel-9"};
  await store.createTask({...automation, id:"once", schedule_type:"once", run_at:"2020-01-01T00:00:00Z"});
  assert.equal((await Promise.all([tickScheduler(store), tickScheduler(store)])).flat().length, 1);
  await store.createRule({...automation, id:"rule", enabled:true, event_type:"notification", condition:{}});
  await evaluateRules(store, "notification", {}, "sim-pixel-9");
  assert.deepEqual((await store.listCommands()).map(c => c.status), ["awaiting_approval", "awaiting_approval"]);
});

test("Vault receipts never claim an unimplemented external connector delivered a note", async t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-vault-"));
  t.after(() => fs.rmSync(dir, {recursive:true, force:true}));
  const store = new LocalJsonStore(path.join(dir, "db"));
  const device = {id:"sim-pixel-9", name:"Simulator", type:"simulator", telemetry:{}};

  const external = await executeActionsForDevice(store, device, [
    {type:"save_to_vault", title:"Private note", content:"secret", destination:"Notion"}
  ]);
  assert.equal(external.status, "failed");
  assert.equal(external.actions[0].status, "blocked");
  assert.match(external.actions[0].detail, /not implemented or connected/i);
  assert.deepEqual(await store.listVault(), []);

  const local = await executeActionsForDevice(store, device, [
    {type:"save_to_vault", title:"Private note", content:"secret", destination:"Marcus"}
  ]);
  assert.equal(local.status, "completed");
  assert.match(local.actions[0].detail, /Brain vault \(Marcus\)/);
  assert.match(local.actions[0].detail, /No external delivery/);
  assert.equal((await store.listVault()).length, 1);
  assert.equal((await store.listVault())[0].destination, "Marcus");
});

test("Execution receipts distinguish blocked, queued and unsupported work", async t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-receipts-"));
  t.after(() => fs.rmSync(dir, {recursive:true, force:true}));
  const store = new LocalJsonStore(path.join(dir, "db"));
  const simulator = {id:"sim-pixel-9", name:"Simulator", type:"simulator", telemetry:{}};
  const missingDevice = await executeActionsForDevice(store, null, [{type:"set_dnd", enabled:true}]);
  assert.equal(missingDevice.status, "failed");
  assert.equal(missingDevice.actions[0].status, "blocked");
  assert.match(missingDevice.result_message, /Nothing was queued or executed/);
  const empty = await executeActionsForDevice(store, simulator, []);
  assert.equal(empty.status, "failed");
  assert.match(empty.result_message, /No executable actions/);

  const unknown = await executeActionsForDevice(store, simulator, [{type:"not_a_real_action", label:"Invented"}]);
  assert.equal(unknown.status, "failed");
  assert.equal(unknown.actions[0].status, "blocked");
  assert.match(unknown.result_message, /Maaf karo.*nahi chal paya/i);

  const android = {id:"pixel-real", name:"Pixel", type:"android", telemetry:{}};
  const mixed = await executeActionsForDevice(store, android, [
    {type:"set_dnd", enabled:true},
    {type:"save_to_vault", title:"Note", destination:"Google Drive"}
  ]);
  assert.equal(mixed.status, "queued");
  assert.deepEqual(mixed.actions.map(a => a.status), ["queued", "blocked"]);
  assert.match(mixed.result_message, /bhej diya/);
  assert.match(mixed.result_message, /nahi chal paya/);
  assert.match(mixed.result_message, /OK aate hi/);
  assert.doesNotMatch(mixed.result_message, /Queued|blocked|step\(s\)|not completion/i);
});

test("Malformed local database is preserved", async t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-corrupt-"));
  t.after(() => fs.rmSync(dir, {recursive:true, force:true}));
  const file = path.join(dir, "db");
  fs.writeFileSync(file, "truncated");
  await assert.rejects(new LocalJsonStore(file).getSettings());
  assert.equal(fs.readFileSync(file, "utf8"), "truncated");
});

test("device auth handles a JSON-string-wrapped map and rejects malformed maps", async t => {
  const original = process.env.JARVIS_DEVICE_TOKENS;
  t.after(() => { process.env.JARVIS_DEVICE_TOKENS = original; });
  const handler = createApiHandler(() => ({}));
  const probe = () => invokeHandler(handler, {method:"GET", url:"/api/commands/poll", headers:{"x-jarvis-token":"test-device"}});
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify(original);
  assert.equal((await probe()).status, 400); // authenticated; missing deviceId
  for (const bad of ['null', '["test-device"]', 'invalid']) {
    process.env.JARVIS_DEVICE_TOKENS = bad;
    assert.equal((await probe()).status, 401);
  }
});
