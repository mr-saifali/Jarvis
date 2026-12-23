/**
 * MARCUS — Native Tool Calling Agent
 * Proper function calling (OpenAI/Anthropic style) ke saath autonomous execution.
 *
 * Ye agent LLM ko tools present karta hai, LLM tool call karta hai,
 * hum execute karte hain, result wapas bhejte hain — repeat.
 *
 * Flow:
 * 1. LLM ko tools do (JSON schema)
 * 2. LLM tool call kare (native function calling)
 * 3. Hum execute karo
 * 4. Result wapas LLM ko do
 * 5. Repeat jab tak task complete na ho
 */
import { getRouter } from "../llm/provider-router.mjs";
import { toolForModel, validateToolCall, isSensitiveTool } from "./tools.mjs";
import { getSafetyGuard, SAFETY_LEVELS } from "./safety-guard.mjs";
import { INSPECT_TOOLS, runInspectTool } from "./inspect.mjs";
import { BROWSER_TOOLS, runBrowserTool } from "./browser-control.mjs";
import { isRateLimited } from "../llm/provider-errors.mjs";

const MAX_ITERATIONS = 8;
const MAX_TOOL_RESULTS = 5000; // chars per tool result

const SYSTEM_PROMPT = `You are MARCUS, an autonomous AI agent with access to phone control tools AND web page inspection tools.

You can take actions on the user's Android phone AND inspect any web page live.

## Tools Categories
- **Device tools**: Control phone (flashlight, volume, apps, alarms, etc.)
- **Inspect tools**: Fetch and analyze web pages (links, images, text, forms, meta, compare)

## Rules
1. Use tools to accomplish the user's request step by step
2. Think before each action — explain what you're doing
3. Use one tool at a time, wait for the result, then decide next step
4. If a step fails, analyze why and try an alternative or stop
5. For sensitive actions (messages, calls), the system will handle approval
6. Complete the task as efficiently as possible — minimum steps
7. For web research, use inspect tools first to gather information
8. For phone actions, use device tools directly

## When Done
When the task is complete, respond with a final summary (no tool call).

## Available Tools
{{TOOL_LIST}}`;

/**
 * Execute a goal using native tool calling
 */
export async function executeWithToolCalling(store, {
  goal,
  deviceId = "auto",
  source = "user",
  maxIterations = MAX_ITERATIONS,
  router: routerOverride = null,
  toolExecutor = null
}) {
  const router = routerOverride || getRouter();
  const runTool = toolExecutor || executeTool;
  if (router.getAvailableProviders().length === 0) {
    return {
      success: false,
      result: "No explicit LLM provider/model configured. Add provider credential, model route, and spending budgets to use tool calling.",
      steps: [{ iteration: 0, type: "error", content: "no_providers" }],
      tokensUsed: 0,
      error: "no_providers"
    };
  }

  const deviceTools = toolForModel();
  const inspectToolSchemas = INSPECT_TOOLS.map(t => ({
    name: t.name,
    description: t.description,
    parameters: t.parameters
  }));
  const browserToolSchemas = BROWSER_TOOLS.map(t => ({
    name: t.name,
    description: t.description,
    parameters: t.parameters
  }));
  const tools = [...deviceTools, ...inspectToolSchemas, ...browserToolSchemas];
  const safety = getSafetyGuard(store);
  const steps = [];
  let totalTokens = 0;
  let iteration = 0;

  // Build tool list for system prompt
  const toolList = tools.map(t => `- ${t.name}: ${t.description}`).join("\n");
  const systemPrompt = SYSTEM_PROMPT.replace("{{TOOL_LIST}}", toolList);

  // Conversation history
  const messages = [
    { role: "system", content: systemPrompt },
    { role: "user", content: `Goal: ${goal}\nDevice: ${deviceId}\n\nStart executing.` }
  ];

  // Add phone state context
  try {
    const device = await store.getDevice(deviceId) || (await store.listDevices())[0];
    if (device?.telemetry) {
      messages.push({
        role: "system",
        content: `Phone state: battery=${device.telemetry.battery || "?"}%, volume=${device.telemetry.volume || "?"}%, dnd=${device.telemetry.dnd ? "on" : "off"}, locked=${device.telemetry.locked ? "yes" : "no"}`
      });
    }
  } catch {}

  const executionId = `exec_${Date.now()}`;

  // Audit start
  await safety.audit({
    action: "agent_tool_call_start",
    prompt: goal,
    source,
    deviceId,
    result: "started",
    safetyLevel: SAFETY_LEVELS.SAFE,
    safetyReason: "Tool calling agent started"
  });

  // Main loop
  while (iteration < maxIterations) {
    iteration++;

    let result;
    try {
      // Native tool calling — LLM decides which tool to call
      result = await router.toolUse(messages, tools, {
        taskType: "multi_step_automation",
        temperature: 0.2,
        maxTokens: 1000
      });
    } catch (err) {
      // Never let a provider failure look like a completed tool run. Rate
      // limits/outages surface as an explicit error code, with the raw
      // provider message kept only in steps for diagnostics.
      const rateLimited = isRateLimited(err);
      steps.push({ iteration, type: "error", content: `LLM error: ${err.message}` });
      await safety.audit({
        action: "agent_tool_call_llm_error",
        prompt: goal,
        source,
        deviceId,
        result: String(err?.message || err).slice(0, 500),
        safetyLevel: SAFETY_LEVELS.SAFE,
        safetyReason: rateLimited ? "Provider rate limited" : "Provider call failed",
        tokensUsed: totalTokens
      });
      return {
        success: false,
        result: rateLimited
          ? "The model is temporarily rate limited. Nothing was executed; try again shortly."
          : "The model could not be reached. Nothing was executed.",
        steps,
        tokensUsed: totalTokens,
        executionId,
        iterations: iteration,
        error: rateLimited ? "rate_limited" : "model_unavailable",
        ...(rateLimited ? { retryable: true } : {})
      };
    }

    totalTokens += result.usage?.total_tokens || 0;
    const toolCalls = result.toolCalls || [];

    // No tool calls → LLM is done (final answer)
    if (!toolCalls.length) {
      const finalContent = result.content || "Task completed.";
      steps.push({ iteration, type: "final", content: finalContent });

      await safety.audit({
        action: "agent_tool_call_complete",
        prompt: goal,
        source,
        deviceId,
        result: finalContent.slice(0, 500),
        safetyLevel: SAFETY_LEVELS.SAFE,
        safetyReason: "Task completed",
        tokensUsed: totalTokens
      });

      return {
        success: true,
        result: finalContent,
        steps,
        tokensUsed: totalTokens,
        executionId,
        iterations: iteration
      };
    }

    // Gemini 3 requires the exact model parts (including thoughtSignature)
    // before any function response can be sent back. Never execute a tool if
    // the provider failed to return that history; otherwise the next request
    // would be invalid and the agent could not recover truthfully.
    const geminiTurn = result.provider === "gemini" || result.provider === "google";
    if (geminiTurn) {
      if (!Array.isArray(result.geminiContent?.parts)) {
        const message = "Gemini returned tool calls without preservable model history; no tool was executed.";
        steps.push({ iteration, type: "error", content: message });
        return {
          success: false,
          result: message,
          steps,
          tokensUsed: totalTokens,
          executionId,
          iterations: iteration,
          error: "invalid_gemini_history"
        };
      }
      messages.push({
        role: "assistant",
        content: result.content || "",
        geminiContent: result.geminiContent
      });
    }

    // Process tool calls — split into sensitive (serial) and independent (parallel)
    const sensitiveCalls = [];
    const independentCalls = [];

    for (const toolCall of toolCalls) {
      const { name } = toolCall;
      if (isSensitiveTool(name)) {
        sensitiveCalls.push(toolCall);
      } else {
        independentCalls.push(toolCall);
      }
    }

    // Execute independent tools in parallel (big speed win)
    if (independentCalls.length > 0) {
      const results = await Promise.allSettled(
        independentCalls.map(tc => runTool(store, tc.name, tc.arguments ?? tc.input ?? {}, { deviceId, source }))
      );

      for (let i = 0; i < independentCalls.length; i++) {
        const tc = independentCalls[i];
        const r = results[i];
        const toolResult = r.status === "fulfilled"
          ? r.value
          : { success: false, error: r.reason?.message || "Unknown error" };

        steps.push({
          iteration,
          type: "action",
          tool: tc.name,
          params: tc.arguments ?? tc.input ?? {},
          thought: result.content || ""
        });
        steps.push({
          iteration,
          type: "observation",
          content: toolResult.status
            ? String(toolResult.result || toolResult.status).slice(0, MAX_TOOL_RESULTS)
            : toolResult.success
              ? String(toolResult.result || "OK").slice(0, MAX_TOOL_RESULTS)
              : `Failed: ${toolResult.error || "Unknown error"}`
        });

        messages.push({
          role: "tool",
          tool_call_id: tc.id || `call_${iteration}_${i}`,
          tool_name: tc.name,
          content: toolResult.success
            ? String(toolResult.result || "OK").slice(0, MAX_TOOL_RESULTS)
            : `Error: ${toolResult.error || toolResult.result}`
        });

        if (toolResult.status) {
          return {
            success: toolResult.status === "completed",
            status: toolResult.status,
            result: toolResult.result,
            command: toolResult.command || null,
            steps,
            tokensUsed: totalTokens,
            executionId,
            iterations: iteration,
            error: toolResult.status === "completed" ? null : toolResult.status
          };
        }
      }
    }

    // Sensitive tools always stop this autonomous run for explicit approval.
    for (const toolCall of sensitiveCalls) {
      const { name } = toolCall;

      // This autonomous loop cannot supply an approval grant or resume after
      // approval. Never execute sensitive tools here, even if a caller asks.
      steps.push({ iteration, type: "thought", content: `Sensitive tool "${name}" requires approval` });
      await safety.audit({
        action: "agent_sensitive_tool_blocked",
        prompt: goal,
        source,
        deviceId,
        result: `Blocked: ${name}`,
        safetyLevel: SAFETY_LEVELS.BLOCKED,
        safetyReason: "Approval required for sensitive action"
      });
      return {
        success: false,
        status: "approval_required",
        result: `${name} was not executed. Submit the exact command through /api/command and approve it explicitly.`,
        steps,
        tokensUsed: totalTokens,
        executionId,
        iterations: iteration,
        error: "approval_required"
      };

    }
  }

  // Max iterations reached
  const partialResult = steps.filter(s => s.type === "final").pop()?.content ||
    "Reached maximum iterations without completing.";

  await safety.audit({
    action: "agent_tool_call_max_iterations",
    prompt: goal,
    source,
    deviceId,
    result: partialResult.slice(0, 500),
    safetyLevel: SAFETY_LEVELS.APPROVAL,
    safetyReason: `Max iterations (${maxIterations}) reached`,
    tokensUsed: totalTokens
  });

  return {
    success: false,
    result: partialResult,
    steps,
    tokensUsed: totalTokens,
    executionId,
    iterations: iteration,
    error: "max_iterations"
  };
}

/**
 * Execute a single tool
 */
async function executeTool(store, toolName, args, context) {
  try {
    // Check if it's an inspect tool
    const inspectTool = INSPECT_TOOLS.find(t => t.name === toolName);
    if (inspectTool) {
      const result = await runInspectTool(toolName, args);
      return {
        success: result.ok !== false,
        result: JSON.stringify(result).substring(0, 2000)
      };
    }

    // Check if it's a browser tool
    const browserTool = BROWSER_TOOLS.find(t => t.name === toolName);
    if (browserTool) {
      const result = await runBrowserTool(store, toolName, args, context);
      return {
        success: result.ok !== false,
        result: JSON.stringify(result).substring(0, 2000)
      };
    }

    // Otherwise, it's a phone/device tool — use dispatchCommand
    const { dispatchCommand } = await import("../engine.mjs");

    // Map tool name to dispatch prompt
    const prompt = buildPromptFromTool(toolName, args);

    const result = await dispatchCommand(store, {
      prompt,
      deviceId: context.deviceId,
      source: context.source,
    });

    const status = result.command?.status || null;
    const summary = result.summary || result.kind || "Command submitted";
    return {
      success: status ? status === "completed" : true,
      status,
      command: result.command || null,
      result: status === "queued"
        ? `Queued for the handset, not executed or verified yet: ${summary}`
        : status === "awaiting_approval"
          ? `Awaiting explicit approval; nothing was executed: ${summary}`
          : status === "failed"
            ? `Command failed: ${result.command?.result_message || summary}`
            : status === "completed"
              ? `Android reported completed: ${result.command?.result_message || summary}`
              : summary
    };
  } catch (err) {
    return {
      success: false,
      error: err.message
    };
  }
}

/**
 * Build a natural language prompt from tool call
 */
function buildPromptFromTool(toolName, args) {
  switch (toolName) {
    case "set_flashlight":
      return args.enabled ? "Turn on flashlight" : "Turn off flashlight";
    case "set_dnd":
      return args.enabled ? "Turn on Do Not Disturb" : "Turn off Do Not Disturb";
    case "set_brightness":
      return `Set brightness to ${args.level || 65}%`;
    case "set_volume":
      return `Set volume to ${args.level || 50}%`;
    case "take_screenshot":
      return "Take a screenshot";
    case "take_photo":
      return args.camera === "back" ? "Take a photo with the back camera" : "Take a selfie";
    case "open_app":
      return `Open ${args.app}`;
    case "send_message":
      return `Open WhatsApp and message ${args.recipient} that ${args.message}`;
    case "send_sms":
      return `Send SMS to ${args.recipient} saying ${args.message}`;
    case "make_call":
      return `Call ${args.recipient}`;
    case "set_alarm":
      return `Set an alarm for ${args.time}`;
    case "set_timer":
      return `Set a timer for ${args.seconds} seconds`;
    case "navigate_maps":
      return `Navigate to ${args.destination}`;
    case "play_youtube":
      return `Play ${args.query} on YouTube`;
    case "media_control":
      return `${args.action} music`;
    case "speak_tts":
      return `Say ${args.text}`;
    case "lock_screen":
      return "Lock the screen";
    case "ring_phone":
      return "Ring my phone";
    case "ui_tap":
      return `Tap ${args.target}`;
    case "ui_scroll":
      return `Scroll ${args.direction || "down"}`;
    case "save_note":
      return `Save note: ${args.content}`;
    case "summarize_notifications":
      return "Summarize unread notifications";
    default:
      return `${toolName}: ${JSON.stringify(args)}`;
  }
}

/**
 * List all available tools with their schemas
 */
export function listAgentTools() {
  const deviceTools = toolForModel();
  const allTools = [
    ...deviceTools.map(t => ({ ...t, sensitive: isSensitiveTool(t.name), category: "device" })),
    ...INSPECT_TOOLS.map(t => ({ ...t, sensitive: false, category: "inspect" })),
    ...BROWSER_TOOLS.map(t => ({ ...t, sensitive: t.name.includes("bookmark") || t.name.includes("history"), category: "browser" }))
  ];
  return {
    total: allTools.length,
    deviceTools: deviceTools.length,
    inspectTools: INSPECT_TOOLS.length,
    browserTools: BROWSER_TOOLS.length,
    tools: allTools.map(t => ({
      name: t.name,
      description: t.description,
      parameters: t.parameters,
      sensitive: t.sensitive,
      category: t.category
    }))
  };
}
