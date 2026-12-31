import {parseWorkflow, selectBranch} from './conditional-workflow.mjs';
import {parseLibraryCommand,applyLibraryCommand} from './automation-library.mjs';
/**
 * MARCUS Execution Engine (Simulator + Cloud Vault + Scheduler + Event Rules)
 */
import { assistantPlan, dailyBriefing } from "./assistant.mjs";
import { makeId } from "./store.mjs";
import { planCommand, planDeterministic, planHasSensitiveActions, isSensitiveAction } from "./planner.mjs";
import { getZonedParts, isTaskDue, matchesRuleCondition } from "./scheduler.mjs";
import { planHybrid } from "./agent/planner.mjs";
import { verifyActions, verificationSummary } from "./agent/verify.mjs";
import { remember } from "./memory/index.mjs";
import { llmConfig, SpendingLimitError } from "./llm/index.mjs";
import { handleDirectMarcusRequest, stripWakeWord } from "./marcus-request.mjs";
import { normalizeVaultDestination, vaultReceipt } from "./vault-destination.mjs";
import { explainFailure } from "./llm/failure-hints.mjs";
import { friendlyActionList } from "./chat/reply-style.mjs";

export async function resolveTargetDevice(store, requestedDeviceId) {
  const devices = await store.listDevices();
  if (requestedDeviceId && requestedDeviceId !== "auto") {
    const exact = devices.find((d) => d.id === requestedDeviceId);
    if (!exact) throw new Error("Unknown target device");
    return exact;
  }
  const onlineAndroid = devices.find((d) => d.type !== "simulator" && d.online);
  if (onlineAndroid) return onlineAndroid;
  return devices.find((d) => d.type === "simulator") || devices[0];
}

export async function executeActionsForDevice(store, device, actions) {
  if (!device) {
    const blockedActions = (Array.isArray(actions) ? actions : []).map((action) => ({
      ...action,
      status: "blocked",
      receiptSource: "brain",
      detail: "No target device was resolved. Nothing was queued or executed."
    }));
    await store.addLog("warn", "brain", "Execution blocked: no target device was resolved.");
    return {
      actions: blockedActions,
      verification: { checks: [], verified: 0, failed: 0, unverifiable: blockedActions.length, ok: false, reason: "no_device" },
      status: "failed",
      result_message: "No target device was resolved. Nothing was queued or executed."
    };
  }
  if (!Array.isArray(actions) || actions.length === 0) {
    return {
      actions: [],
      verification: { checks: [], verified: 0, failed: 0, unverifiable: 0, ok: false, reason: "empty" },
      status: "failed",
      result_message: "No executable actions were returned. Nothing was queued or changed."
    };
  }
  const telemetry = { ...(device.telemetry || {}) };
  const screenMessages = Array.isArray(telemetry.screenMessages)
    ? [...telemetry.screenMessages]
    : [];
  const alarms = Array.isArray(telemetry.alarms) ? [...telemetry.alarms] : [];
  const stepResults = [];
  let summaryBuffer = "";
  let blockedCount = 0;

  for (const action of actions) {
    if (action.stopOnFailure && blockedCount) {
      stepResults.push({...action,status:"skipped",detail:"Earlier workflow step blocked"});
      continue;
    }
    if (action.type === "summarize_notifications") {
      const notifs = await store.listNotifications(20);
      const unread = notifs.filter((n) => !n.read && n.device_id === device?.id);
      summaryBuffer =
        unread.length > 0
          ? unread
              .map((n) => `• [${n.app}] ${n.sender || "System"}: ${n.text || ""}`)
              .join("\n")
          : "No unread notifications are present in the Brain store for this device. Other apps and channels were not checked.";
      stepResults.push({ ...action, status: "done", detail: `Summarized ${unread.length} unread notification(s)` });
      await store.addLog("info", "cloud", `Summarized ${unread.length} unread notifications.`);
      continue;
    }

    if (action.type === "save_to_vault") {
      const receipt = vaultReceipt(action.destination);
      const destination = normalizeVaultDestination(action.destination);
      const title = action.title || "Marcus Cloud Note";
      if (!receipt.ok) {
        blockedCount += 1;
        stepResults.push({ ...action, status: receipt.status, detail: receipt.detail });
        await store.addLog("warn", "vault", receipt.detail);
        continue;
      }
      const content =
        summaryBuffer ||
        action.content ||
        `Saved by Marcus at ${new Date().toISOString()}`;
      await store.createVaultEntry({
        id: makeId("vault"),
        destination,
        title,
        content
      });
      stepResults.push({ ...action, status: receipt.status, detail: receipt.detail });
      await store.addLog("info", "vault", `Saved "${title}" to Brain vault (${destination}); no external delivery performed.`);
      continue;
    }

    // Simulator execution
    if (!device || device.type === "simulator") {
      if (telemetry.locked && action.requiresUnlock) {
        blockedCount += 1;
        stepResults.push({
          ...action,
          status: "blocked",
          detail: "Blocked by lock screen — unlock phone to run UI steps"
        });
        await store.addLog(
          "warn",
          "simulator",
          `Skipped UI step "${action.label}" because simulator screen is locked.`
        );
        continue;
      }

      switch (action.type) {
        case "open_settings":
          telemetry.activeApp = `Settings: ${action.panel}`;
          break;
        case "open_app":
          telemetry.activeApp = action.app || "Launcher";
          break;
        case "send_message":
          telemetry.activeApp = action.app || "WhatsApp";
          screenMessages.push({
            id: makeId("msg"),
            app: action.app || "WhatsApp",
            from: "You (Marcus)",
            to: action.recipient || "Contact",
            text: action.message || "",
            at: new Date().toISOString()
          });
          break;
        case "reply_notification":
          screenMessages.push({
            id: makeId("msg"),
            app: action.app || "WhatsApp",
            from: "You (Auto-Reply)",
            to: action.sender || "Sender",
            text: action.message || "",
            at: new Date().toISOString()
          });
          break;
        case "set_dnd":
          telemetry.dnd = Boolean(action.enabled);
          break;
        case "set_brightness":
          telemetry.brightness = Math.max(5, Math.min(100, Number(action.level || 65)));
          break;
        case "set_flashlight":
          telemetry.flashlight = Boolean(action.enabled);
          break;
        case "set_volume":
          if (action.mode === "mute") telemetry.volume = 0;
          else if (typeof action.level === "number") telemetry.volume = Math.max(0, Math.min(100, action.level));
          break;
        case "set_battery_saver":
          telemetry.batterySaver = action.enabled !== false;
          break;
        case "set_alarm":
          alarms.push({ time: action.time || "06:30", label: action.alarmLabel || "Alarm" });
          telemetry.activeApp = "Clock";
          break;
        case "lock_screen":
          telemetry.locked = true;
          break;
        case "navigate_home":
          telemetry.activeApp = "Launcher";
          break;
        case "navigate_back":
          telemetry.activeApp = "Launcher";
          break;
        case "notify":
        case "send_sms":
        case "make_call":
        case "media_control":
        case "speak_tts":
        case "ring_phone":
        case "take_screenshot":
        case "set_timer":
        case "open_url":
        case "navigate_maps":
        case "play_youtube":
        case "copy_clipboard":
        case "ui_tap":
        case "ui_scroll":
        case "open_quick_settings":
        case "open_notifications":
          break;
        default:
          blockedCount += 1;
          stepResults.push({
            ...action,
            status: "blocked",
            detail: `Unsupported simulator action: ${action.type || "unknown"}. Nothing was executed.`
          });
          await store.addLog("warn", "simulator", `Blocked unsupported action: ${action.type || "unknown"}`);
          continue;
      }

      stepResults.push({ ...action, status: "done" });
      await store.addLog("info", "simulator", `Executed: ${action.label}`);
    } else {
      // Real Android device action stays queued for the device
      stepResults.push({ ...action, status: "queued" });
    }
  }

  if (device && device.type === "simulator") {
    telemetry.screenMessages = screenMessages.slice(-20);
    telemetry.alarms = alarms.slice(-10);
    await store.upsertDevice({
      ...device,
      last_seen_at: new Date().toISOString(),
      telemetry
    });
  }

  // Verify: simulator par asar telemetry par dikhta hai; real device par action
  // queue rehta hai, wahan verify possible nahi (device ack baad me aayega).
  const verification = device && device.type === "simulator"
    ? verifyActions({ telemetry }, actions)
    : { checks: [], verified: 0, failed: 0, unverifiable: (actions || []).length, ok: null, reason: "queued" };
  const queuedCount = stepResults.filter((action) => action.status === "queued").length;
  const status = blockedCount > 0 && queuedCount === 0
    ? "failed"
    : queuedCount > 0
      ? "queued"
      : "completed";
  const queuedLabels = friendlyActionList(stepResults.filter((action) => action.status === "queued"));
  const blockedLabels = friendlyActionList(stepResults.filter((action) => action.status === "blocked"));
  const resultMessage = queuedCount > 0
    ? `${queuedLabels || `${queuedCount} kaam`} bhej diya${blockedCount > 0 ? `, par ${blockedLabels || `${blockedCount} kaam`} nahi chal paya` : ""}. Phone se OK aate hi batata hoon.`
    : blockedCount > 0
      ? `Maaf karo, ${blockedLabels || `${blockedCount} kaam`} nahi chal paya.`
      : `${friendlyActionList(stepResults) || `${actions.length} kaam`} ho gaya${verification.checks.length ? ` · ${verificationSummary(verification)}` : ""}`;

  return {
    actions: stepResults.map((action) => ({ ...action, receiptSource: "brain" })),
    verification,
    status,
    result_message: resultMessage
  };
}

export async function dispatchCommand(store, { prompt: rawPrompt, deviceId = "auto", source = "user", operator = null }) {
  const settings = await store.getSettings();
  if (source === "device" && !(await store.getDevice(deviceId))) throw new Error("Register device first");
  const prompt = stripWakeWord(rawPrompt);
  if (!prompt) {
    const device = await resolveTargetDevice(store, deviceId).catch(() => null);
    const direct = await handleDirectMarcusRequest(store, { prompt: rawPrompt, settings, device, operator, source, deviceId });
    if (direct) return direct;
    throw Object.assign(new Error("Say a command after “Marcus”, for example: Marcus, status report."), { status: 400 });
  }
  const directDevice = await resolveTargetDevice(store, deviceId).catch(() => null);
  const direct = await handleDirectMarcusRequest(store, { prompt, settings, device: directDevice, operator, source, deviceId });
  if (direct) return direct;
  const recipe = parseLibraryCommand(prompt);
  if (recipe) {
    const target = recipe.verb === 'list' ? null : await resolveTargetDevice(store,deviceId);
    return applyLibraryCommand(store,recipe,target?.id);
  }
  const agentMode = process.env.JARVIS_AGENT_MODE || "prefer";
  const compound = /;|\b(?:and then|then|aur|phir|fir)\b/i.test(prompt);
  let agentTrace = null; // { agentStatus, agentReason }

  const tryAgent = async (deterministicPlan, { modelOnly = false } = {}) => {
    if (!deterministicPlan || deterministicPlan.kind !== "command" || !llmConfig().enabled) return null;
    try {
      // Compound requests must be planned as a whole; a partial deterministic
      // parse would silently drop steps, so ask the model directly in that case.
      const agentResult = await dispatchAgentCommand(store, {
        prompt, deviceId, source, deterministic: modelOnly ? null : deterministicPlan
      });
      if (agentResult.planSource === "model") {
        return { ...agentResult, agentStatus: "model", agentReason: "" };
      }
      agentTrace = {
        agentStatus: "fallback",
        agentReason: agentResult.planError || "Model plan unavailable; deterministic plan used"
      };
      return null;
    } catch (err) {
      if (err instanceof SpendingLimitError || err?.name === "SpendingLimitError") {
        throw explainFailure(err);
      }
      agentTrace = {
        agentStatus: "fallback",
        agentReason: String(err?.message || "Agent plan failed").slice(0, 160)
      };
      await store.addLog("warn", "agent", `Agent plan failed, using deterministic plan: ${err.message}`);
      return null;
    }
  };

  const flow = parseWorkflow(prompt);
  let workflowPlan;
  if (flow) {
    const target = await resolveTargetDevice(store, deviceId);
    deviceId = target.id;
    const branch = selectBranch(flow, target);
    if (!branch) return {kind:"workflow",summary:"Condition not met. No actions queued."};
    workflowPlan = await planCommand(branch, settings.llm_config, new Date(), true);
  }
  const builtin = !flow && await assistantPlan(store, settings, prompt, source);

  // Prefer mode: compound and long novel requests go to the agent directly on
  // the configured model route. Never make a second model call if it falls back.
  let plan;
  let agentAttempted = false;
  if (!flow && agentMode === "prefer" && llmConfig().enabled && (compound || prompt.length > 180)
      && (!builtin || builtin.kind === "command")) {
    agentAttempted = true;
    const agentResult = await tryAgent(builtin || planDeterministic(prompt), { modelOnly: true });
    if (agentResult) return agentResult;
    plan = builtin || planDeterministic(prompt);
  } else if (workflowPlan || builtin) {
    plan = workflowPlan || builtin;
  } else {
    try {
      plan = await planCommand(prompt, settings.llm_config);
    } catch (err) {
      if (err instanceof SpendingLimitError || err?.name === "SpendingLimitError") throw explainFailure(err);
      if (err?.code === "PLANNER_UNAVAILABLE" && llmConfig().enabled) {
        // Novel single-intent requests can still be handled by the agent's
        // validated tool schema when the workflow planner rejected the shape.
        agentAttempted = true;
        const agentResult = await tryAgent(planDeterministic(prompt));
        if (agentResult) return agentResult;
        throw explainFailure(err);
      }
      throw explainFailure(err);
    }
    if (plan.kind === "command" && agentMode !== "off" && llmConfig().enabled) {
      const fallbackIntent = plan.actions.some((a) => a.label?.startsWith("Execute intent:"));
      if (fallbackIntent) {
        agentAttempted = true;
        const agentResult = await tryAgent(plan);
        if (agentResult) return agentResult;
        throw explainFailure(Object.assign(
          new Error("Action planner unavailable. Nothing was queued; try again or use a built-in command."),
          { code: "PLANNER_UNAVAILABLE", status: 400 }
        ));
      }
      agentTrace = { agentStatus: "deterministic", agentReason: "Known command" };
    }
  }
  // Never queue an "Execute intent:" notification stub as if it were the
  // requested device action — fail with an actionable reason instead.
  if (plan.kind === "command"
      && plan.actions.some((a) => a.label?.startsWith("Execute intent:"))) {
    throw explainFailure(Object.assign(
      new Error("Action planner unavailable. Nothing was queued; try again or use a built-in command."),
      { code: "PLANNER_UNAVAILABLE", status: 400 }
    ));
  }
  const withAgentTrace = (result) => agentTrace ? { ...result, ...agentTrace } : result;
  if (plan.kind === "routine") return plan;
  if (builtin?.kind === "briefing") {
    const device = await resolveTargetDevice(store, deviceId);
    return {kind:"briefing", summary:await dailyBriefing(store,device,settings.timezone)};
  }
  const reminder = builtin?.kind === "schedule" && builtin.actions.every(a=>a.type === "reminder");
  if (source === "device" && plan.kind !== "command" && !reminder) throw new Error("Only own-device reminders may be scheduled from a phone");
  if (reminder && deviceId === "auto") deviceId = (await resolveTargetDevice(store, deviceId)).id;

  if (plan.kind === "schedule" && plan.schedule) {
    const task = await store.createTask({
      id: makeId("task"),
      name: plan.schedule.name,
      prompt,
      schedule_type: plan.schedule.schedule_type,
      cron_expr: plan.schedule.cron_expr,
      interval_seconds: plan.schedule.interval_seconds,
      run_at: plan.schedule.run_at,
      enabled: true,
      target_device_id: deviceId || "auto",
      actions: plan.actions
    });
    await store.addLog("info", "scheduler", `Created ${task.schedule_type} schedule: ${task.name}`);
    return withAgentTrace({ kind: "schedule", task, summary: plan.summary });
  }

  if (plan.kind === "rule" && plan.rule) {
    const rule = await store.createRule({
      id: makeId("rule"),
      name: plan.rule.name,
      prompt,
      event_type: plan.rule.event_type,
      condition: plan.rule.condition,
      actions: plan.actions,
      enabled: true,
      cooldown_seconds: plan.rule.cooldown_seconds ?? 60,
      target_device_id: deviceId || "auto"
    });
    await store.addLog("info", "rules", `Created ${rule.event_type} rule: ${rule.name}`);
    return withAgentTrace({ kind: "rule", rule, summary: plan.summary });
  }

  const device = await resolveTargetDevice(store, deviceId);
  const needsApproval = planHasSensitiveActions(plan.actions);

  if (needsApproval) {
    const cmd = await store.createCommand({
      id: makeId("cmd"),
      prompt,
      summary: plan.summary,
      source,
      device_id: device?.id || "sim-pixel-9",
      device_name: device?.name || "Android Phone Simulator",
      actions: plan.actions.map((a) => ({ ...a, status: "awaiting_approval" })),
      status: "awaiting_approval",
      result_message: "Waiting for user confirmation (sensitive action)"
    });
    await store.addLog("warn", "safety", `Awaiting approval for: "${prompt}"`);
    return withAgentTrace({ kind: "command", command: cmd, summary: plan.summary });
  }

  const exec = await executeActionsForDevice(store, device, plan.actions);
  const cmd = await store.createCommand({
    id: makeId("cmd"),
    prompt,
    summary: plan.summary,
    source,
    device_id: device?.id || "sim-pixel-9",
    device_name: device?.name || "Android Phone Simulator",
    actions: exec.actions,
    status: exec.status,
    result_message: exec.result_message,
    verification: exec.verification
  });

  return withAgentTrace({ kind: "command", command: cmd, summary: plan.summary, verification: exec.verification });
}

/**
 * Marcus X agent path: model plan (validated) → memory → approval → execution.
 * Deterministic planner isolated nahi hota; ye sirf novel/compound requests ke liye hai.
 */
export async function dispatchAgentCommand(store, { prompt, deviceId = "auto", source = "user", sessionId = null, planner = null, deterministic = null }) {
  const device = await resolveTargetDevice(store, deviceId);
  const { plan, source: planSource, error: planError } = await planHybrid(store, {
    prompt,
    device,
    deterministic,
    allowModel: true,
    planner
  });
  if (!plan || !Array.isArray(plan.actions) || !plan.actions.length) {
    await store.addLog("info", "agent", `Agent produced no actions for: "${prompt}"`);
    return { kind: "agent", summary: plan?.summary || "Kuch karna nahi tha.", actions: [], planSource };
  }

  for (const text of plan.remember || []) {
    try {
      await remember(store, { text, source: "agent", deviceId: device?.id });
    } catch (err) {
      await store.addLog("warn", "memory", `Agent memory write failed: ${err.message}`);
    }
  }

  // Autonomous/agent execution always requires the same explicit approval as
  // the normal command path. Neither a settings toggle nor a caller can opt out.
  const needsApproval = plan.actions.some((a) => a.requiresConfirm || isSensitiveAction(a));

  if (needsApproval) {
    const cmd = await store.createCommand({
      id: makeId("cmd"),
      prompt,
      summary: plan.summary,
      source,
      device_id: device?.id || "sim-pixel-9",
      device_name: device?.name || "Android Phone Simulator",
      actions: plan.actions.map((a) => ({ ...a, status: "awaiting_approval" })),
      status: "awaiting_approval",
      result_message: "Waiting for user confirmation (agent plan)"
    });
    await store.addLog("warn", "safety", `Agent plan awaiting approval: "${prompt}"`);
    return { kind: "agent", command: cmd, summary: plan.summary, planSource, planError: planError || null };
  }

  const exec = await executeActionsForDevice(store, device, plan.actions);
  const cmd = await store.createCommand({
    id: makeId("cmd"),
    prompt,
    summary: plan.summary,
    source,
    device_id: device?.id || "sim-pixel-9",
    device_name: device?.name || "Android Phone Simulator",
    actions: exec.actions,
    status: exec.status,
    result_message: exec.result_message,
    verification: exec.verification
  });
  await store.addLog(
    exec.verification.checks.length
      ? (exec.verification.failed ? "warn" : "info")
      : "info",
    "agent",
    `Agent (${planSource}): ${plan.summary} · ${verificationSummary(exec.verification)}`
  );
  return {
    kind: "agent",
    command: cmd,
    summary: plan.summary,
    planSource,
    verification: exec.verification,
    planError: planError || null
  };
}

export async function approveCommand(store, commandId) {
  const cmd = await store.getCommand(commandId);
  if (!cmd) return null;
  if (cmd.status !== "awaiting_approval") return cmd;

  if (!(await store.updateCommand(commandId, {status:"approving"}, "awaiting_approval"))) return store.getCommand(commandId);
  const device = await resolveTargetDevice(store, cmd.device_id);
  const approvedAt = new Date().toISOString();
  const approvedActions = (cmd.actions || []).map((action) => ({
    ...action,
    approved: true,
    approved_at: approvedAt
  }));
  const exec = await executeActionsForDevice(store, device, approvedActions);
  const updated = await store.updateCommand(commandId, {
    actions: exec.actions,
    status: exec.status,
    result_message: exec.result_message
  });
  await store.addLog("info", "safety", `Approval recorded for command ${commandId}; resulting status: ${updated?.status || "not reported"}`);
  return updated;
}

export async function cancelCommand(store, commandId) {
  const cmd = await store.getCommand(commandId);
  if (!cmd) return null;
  if (!["awaiting_approval", "queued"].includes(cmd.status)) return cmd;
  const updated = await store.updateCommand(commandId, {
    status: "cancelled",
    result_message: "Cancelled by user"
  }, cmd.status);
  await store.addLog("info", "brain", `Cancelled command ${commandId}`);
  return updated;
}

async function automationResult(store, device, actions) {
  if (planHasSensitiveActions(actions)) {
    return {
      actions: actions.map((action) => ({ ...action, status: "awaiting_approval" })),
      status: "awaiting_approval",
      result_message: "Review this automation run before execution"
    };
  }
  return executeActionsForDevice(store, device, actions);
}

export async function tickScheduler(store, now = new Date()) {
  const settings = await store.getSettings();
  const timeZone = settings.timezone || "Asia/Kolkata";
  const tasks = await store.listTasks();
  const fired = [];

  for (const task of tasks) {
    if (!isTaskDue(task, now, timeZone)) continue;

    const parts = getZonedParts(now, timeZone);
    const claimed = await store.updateTask(task.id, {
      last_run_at: now.toISOString(),
      last_run_minute_key: parts.minuteKey,
      run_count: Number(task.run_count || 0) + 1,
      enabled: task.schedule_type === "once" ? false : task.enabled
    }, task.run_count);
    if (!claimed) continue;
    const device = await resolveTargetDevice(store, task.target_device_id);
    const exec = await automationResult(store, device, task.actions || []);

    const cmd = await store.createCommand({
      id: makeId("cmd"),
      prompt: `[Schedule: ${task.name}] ${task.prompt}`,
      summary: task.name,
      source: "schedule",
      device_id: device?.id || "sim-pixel-9",
      device_name: device?.name || "Android Phone Simulator",
      actions: exec.actions,
      status: exec.status,
      result_message: exec.result_message
    });

    await store.addLog("info", "scheduler", `Triggered scheduled task "${task.name}"`);
    fired.push({ taskId: task.id, commandId: cmd.id });
  }

  return fired;
}

export async function evaluateRules(store, eventType, payload, deviceId, now = new Date(), previous = null) {
  const rules = await store.listRules();
  const triggered = [];

  for (const rule of rules) {
    if (!matchesRuleCondition(rule, eventType, payload, now, previous)) continue;

    const targetId =
      rule.target_device_id && rule.target_device_id !== "auto"
        ? rule.target_device_id
        : deviceId;
    if (targetId !== deviceId) continue;
    const device = await resolveTargetDevice(store, targetId);
    const exec = await automationResult(store, device, rule.actions || []);

    const cmd = await store.createCommand({
      id: makeId("cmd"),
      prompt: `[Rule: ${rule.name}] ${rule.prompt}`,
      summary: rule.name,
      source: "rule",
      device_id: device?.id || "sim-pixel-9",
      device_name: device?.name || "Android Phone Simulator",
      actions: exec.actions,
      status: exec.status,
      result_message: exec.result_message
    });

    await store.updateRule(rule.id, {
      last_triggered_at: now.toISOString(),
      hit_count: Number(rule.hit_count || 0) + 1
    });

    await store.addLog("info", "rules", `Rule "${rule.name}" fired on ${eventType} event.`);
    triggered.push({ ruleId: rule.id, commandId: cmd.id });
  }

  return triggered;
}
