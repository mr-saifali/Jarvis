import { reminderPlan } from "./assistant.mjs";
import { planDeterministic, planHasSensitiveActions } from "./planner.mjs";
import { makeId } from "./store.mjs";

// A phone may automate only these non-communication, non-arbitrary-UI actions.
// Anything else stays on the existing operator/approval path.
const SAFE_ACTIONS = new Set([
  "reminder",
  "notify",
  "set_dnd",
  "set_brightness",
  "set_volume",
  "set_flashlight",
  "media_control",
  "speak_tts"
]);

function problem(message, status = 400) {
  return Object.assign(new Error(message), { status });
}

function validateClockTimes(prompt) {
  const patterns = [
    /\bat\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?/gi,
    /\b(\d{1,2})(?::(\d{2}))?\s*baje\b/gi
  ];
  for (const pattern of patterns) {
    for (const match of prompt.matchAll(pattern)) {
      const hour = Number.parseInt(match[1], 10);
      const minute = Number.parseInt(match[2] || "0", 10);
      const suffix = (match[3] || "").toLowerCase();
      if (minute > 59 || (suffix ? hour < 1 || hour > 12 : hour > 23)) {
        throw problem("Enter a valid time, for example 08:30 or 8:30 PM.");
      }
    }
  }
  for (const match of prompt.matchAll(/\b(?:brightness|volume)\s*(?:to\s*)?(\d{1,3})/gi)) {
    const value = Number.parseInt(match[1], 10);
    const minimum = match[0].toLowerCase().startsWith("brightness") ? 5 : 0;
    if (value < minimum || value > 100) throw problem(`Enter a value from ${minimum} to 100.`);
  }
}

function validatedActions(actions) {
  if (!Array.isArray(actions) || actions.length === 0 || actions.length > 8) {
    throw problem("Describe one to eight validated automation steps.");
  }
  if (planHasSensitiveActions(actions)) {
    throw problem("Sensitive automation steps require the existing explicit approval path.", 403);
  }
  return actions.map((action) => {
    if (!action || !SAFE_ACTIONS.has(action.type) || action.requiresConfirm || action.requiresUnlock) {
      throw problem("This automation action is not available from a phone. Use a reminder, notification, DND, brightness, volume, media or speech step.", 403);
    }
    if (["reminder", "notify", "speak_tts"].includes(action.type)) {
      const text = String(action.message || action.text || "").trim();
      if (!text || text.length > 500) throw problem("Automation messages must be between 1 and 500 characters.");
    }
    if (action.type === "set_brightness" && (!Number.isFinite(action.level) || action.level < 5 || action.level > 100)) {
      throw problem("Brightness must be between 5 and 100.");
    }
    if (action.type === "set_volume" && action.mode === "level" &&
      (!Number.isFinite(action.level) || action.level < 0 || action.level > 100)) {
      throw problem("Volume must be between 0 and 100.");
    }
    return { ...action, requiresUnlock: false };
  });
}

async function registeredDevice(store, deviceId) {
  const device = await store.getDevice(deviceId);
  if (!device || device.id !== deviceId) throw problem("Register this phone with Pair now first.", 403);
  return device;
}

export async function createDeviceAutomation(store, { prompt, deviceId, now = new Date() }) {
  const clean = String(prompt || "").trim();
  if (!clean || clean.length > 1000) throw problem("Describe an automation in 1–1000 characters.");
  const device = await registeredDevice(store, deviceId);

  validateClockTimes(clean);
  const settings = await store.getSettings();
  const planningText = clean.replace(
    /^(?:please\s+)?remind\s+me\s+(?=every\s+|in\s+\d)/i,
    ""
  );
  const reminder = reminderPlan(planningText, now, settings.timezone || "Asia/Kolkata");
  const plan = reminder || planDeterministic(planningText, now);
  if (plan.kind !== "schedule" && plan.kind !== "rule") {
    throw problem("Use a time-based request such as ‘Every day at 08:00 notify me to drink water’ or ‘In 30 minutes notify me to stretch’.");
  }
  const actions = validatedActions(plan.actions);
  const common = {
    name: String(plan.schedule?.name || plan.rule?.name || clean).slice(0, 100),
    prompt: clean,
    actions,
    target_device_id: device.id,
    enabled: true
  };

  if (plan.kind === "schedule") {
    if (!plan.schedule) throw problem("The schedule could not be validated. Nothing was created.");
    const existing = (await store.listTasks()).find((task) =>
      task.target_device_id === device.id && task.name === common.name && task.prompt === clean
    );
    if (existing) {
      const task = existing.enabled ? existing : await store.updateTask(existing.id, { enabled: true });
      return {
        kind: "schedule",
        task: taskView(task || existing),
        summary: "Existing schedule is enabled",
        duplicate: true
      };
    }
    const task = await store.createTask({
      id: makeId("task"),
      ...common,
      schedule_type: plan.schedule.schedule_type,
      cron_expr: plan.schedule.cron_expr || null,
      interval_seconds: plan.schedule.interval_seconds || null,
      run_at: plan.schedule.run_at || null
    });
    await store.addLog("info", "scheduler", `Created own-device schedule: ${task.name}`);
    return { kind: "schedule", task: taskView(task), summary: plan.summary || "Schedule created" };
  }

  if (!plan.rule) throw problem("The automation rule could not be validated. Nothing was created.");
  const existing = (await store.listRules()).find((rule) =>
    rule.target_device_id === device.id && rule.name === common.name && rule.prompt === clean
  );
  if (existing) {
    const rule = existing.enabled ? existing : await store.updateRule(existing.id, { enabled: true });
    return {
      kind: "rule",
      rule: ruleView(rule || existing),
      summary: "Existing rule is enabled",
      duplicate: true
    };
  }
  const rule = await store.createRule({
    id: makeId("rule"),
    ...common,
    event_type: plan.rule.event_type,
    condition: plan.rule.condition || {},
    cooldown_seconds: Math.max(0, Number(plan.rule.cooldown_seconds ?? 60))
  });
  await store.addLog("info", "rules", `Created own-device rule: ${rule.name}`);
  return { kind: "rule", rule: ruleView(rule), summary: plan.summary || "Automation rule created" };
}

function taskView(task) {
  return {
    id: task.id,
    name: task.name,
    schedule_type: task.schedule_type,
    cron_expr: task.cron_expr || null,
    interval_seconds: task.interval_seconds || null,
    run_at: task.run_at || null,
    enabled: Boolean(task.enabled),
    last_run_at: task.last_run_at || null,
    run_count: Number(task.run_count || 0),
    actions: task.actions || []
  };
}

function ruleView(rule) {
  return {
    id: rule.id,
    name: rule.name,
    event_type: rule.event_type,
    condition: rule.condition || {},
    enabled: Boolean(rule.enabled),
    last_triggered_at: rule.last_triggered_at || null,
    hit_count: Number(rule.hit_count || 0),
    actions: rule.actions || []
  };
}

export async function listDeviceAutomations(store, deviceId) {
  await registeredDevice(store, deviceId);
  const [tasks, rules] = await Promise.all([store.listTasks(), store.listRules()]);
  return {
    tasks: tasks.filter((task) => task.target_device_id === deviceId).map(taskView),
    rules: rules.filter((rule) => rule.target_device_id === deviceId).map(ruleView)
  };
}

async function ownedAutomation(store, deviceId, id, kind) {
  await registeredDevice(store, deviceId);
  const row = kind === "task" ? await store.getTask(id) : await store.getRule(id);
  if (!row || row.target_device_id !== deviceId) throw problem("Automation not found on this phone.", 404);
  return row;
}

export async function setDeviceAutomationEnabled(store, { deviceId, id, kind, enabled }) {
  if (kind !== "task" && kind !== "rule") throw problem("Unknown automation type.");
  if (typeof enabled !== "boolean") throw problem("enabled must be true or false.");
  await ownedAutomation(store, deviceId, id, kind);
  const updated = kind === "task"
    ? await store.updateTask(id, { enabled })
    : await store.updateRule(id, { enabled });
  if (!updated) throw problem("Automation changed elsewhere. Refresh and try again.", 409);
  return { kind, automation: kind === "task" ? taskView(updated) : ruleView(updated) };
}

export async function deleteDeviceAutomation(store, { deviceId, id, kind }) {
  if (kind !== "task" && kind !== "rule") throw problem("Unknown automation type.");
  await ownedAutomation(store, deviceId, id, kind);
  if (kind === "task") await store.deleteTask(id);
  else await store.deleteRule(id);
  return { ok: true, id, kind, deleted: true };
}
