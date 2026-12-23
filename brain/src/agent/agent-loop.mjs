// MARCUS — Agent Loop (ReAct-style: Think → Act → Observe → Repeat)
// Autonomous multi-step execution with tool calling, reflection, and safety
import { getRouter } from '../llm/provider-router.mjs';
import { getToolRegistry } from './tool-registry.mjs';
import { getSafetyGuard, SAFETY_LEVELS } from './safety-guard.mjs';
import { ContextBuilder } from '../context/context-builder.mjs';
import { MemoryEngine } from '../memory/memory-engine.mjs';
import { vaultReceipt } from '../vault-destination.mjs';

// Agent loop states
export const AGENT_STATES = {
  THINKING: 'thinking',
  ACTING: 'acting',
  OBSERVING: 'observing',
  REFLECTING: 'reflecting',
  COMPLETE: 'complete',
  FAILED: 'failed',
  BLOCKED: 'blocked'
};

// Max iterations to prevent infinite loops
const MAX_ITERATIONS = 10;

// System prompt for agent mode
const AGENT_SYSTEM_PROMPT = `You are MARCUS, an autonomous AI agent managing the user's Android device.

You have access to tools. Use them to accomplish the user's request step by step.

## Rules
1. Think before each action — explain what you're doing and why
2. Use one tool at a time, wait for the result, then decide next step
3. If a step fails, analyze why and try an alternative or stop
4. For sensitive actions (messages, calls), the system will ask for approval
5. Complete the task as efficiently as possible — minimum steps
6. If you need information you don't have, use search tools first

## Response Format
For each step, respond with:
THOUGHT: [your reasoning]
ACTION: [tool_name]
PARAMS: [JSON arguments]

When done, respond with:
FINAL: [summary of what was accomplished]

## Available Tools
{{TOOL_LIST}}

{{CONTEXT}}`;

export class AgentLoop {
  constructor(store, config = {}) {
    this.store = store;
    config = config || {};
    this.config = {
      maxIterations: config.maxIterations || MAX_ITERATIONS,
      temperature: config.temperature || 0.3,
      enableReflection: config.enableReflection ?? true,
      taskType: config.taskType || 'multi_step_automation',
      ...config
    };

    // Initialize components
    this.router = getRouter();
    this.tools = getToolRegistry();
    this.safety = getSafetyGuard(store);
    this.memory = new MemoryEngine(store);
    this.contextBuilder = new ContextBuilder(store, this.memory);

    this._executionState = new Map(); // Track active executions
  }

  /**
   * Execute an autonomous agent task
   * @param {Object} params
   * @param {string} params.goal - What to accomplish
   * @param {string} params.deviceId - Target device
   * @param {string} params.source - 'user' | 'device' | 'schedule'
   * @returns {Promise<{success: boolean, result: string, steps: Array, tokensUsed: number}>}
   */
  async execute(params) {
    const {
      goal,
      deviceId = 'auto',
      source = 'user',
      context = {}
    } = params;

    const executionId = `exec_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`;
    const steps = [];
    let totalTokens = 0;
    let iteration = 0;

    // Bina API key ke loop ko 10 baar fail hone mat do — turant saaf jawaab do.
    let availableProviders = [];
    try {
      availableProviders = this.router.getAvailableProviders();
    } catch { /* router bhi nahi bana */ }
    if (availableProviders.length === 0) {
      return {
        success: false,
        result: 'Koi explicit LLM provider/model configured nahi hai — provider credential, model route aur spending budgets chahiye. Deterministic controls available hain.',
        steps: [{ iteration: 0, type: 'error', content: 'no_providers' }],
        tokensUsed: 0,
        executionId,
        error: 'no_providers'
      };
    }

    // Safety check
    const safetyResult = this.safety.evaluate({
      prompt: goal,
      source,
      actions: [],
      deviceId
    });

    if (safetyResult.level === SAFETY_LEVELS.BLOCKED) {
      await this.safety.audit({
        action: 'agent_execute_blocked',
        prompt: goal,
        source,
        deviceId,
        result: 'blocked',
        safetyLevel: safetyResult.level,
        safetyReason: safetyResult.reason
      });

      return {
        success: false,
        result: `Blocked by safety: ${safetyResult.reason}`,
        steps,
        tokensUsed: 0,
        executionId
      };
    }

    // Build initial context
    const { messages: contextMessages } = await this.contextBuilder.build({
      userMessage: goal,
      deviceId,
      source,
      includeMemories: true,
      includeDeviceState: true,
      includeTimeProfile: true
    });

    // Replace system prompt with agent version
    const toolList = this.tools.list().map(t => `- ${t.name}: ${t.description}`).join('\n');
    const agentSystemPrompt = AGENT_SYSTEM_PROMPT
      .replace('{{TOOL_LIST}}', toolList)
      .replace('{{CONTEXT}}', contextMessages[0]?.content || '');

    const conversation = [
      { role: 'system', content: agentSystemPrompt },
      { role: 'user', content: goal }
    ];

    // Agent loop
    while (iteration < this.config.maxIterations) {
      iteration++;

      try {
        // THINK: Get next action from LLM
        const llmResult = await this.router.chat(conversation, {
          taskType: this.config.taskType,
          temperature: this.config.temperature,
          maxTokens: 1024
        });

        totalTokens += llmResult.usage?.total_tokens || 0;
        const response = llmResult.content;

        // Parse response
        const parsed = this._parseResponse(response);

        if (parsed.type === 'final') {
          // Task complete
          steps.push({ iteration, type: 'final', content: parsed.content });

          await this.safety.audit({
            action: 'agent_complete',
            prompt: goal,
            source,
            deviceId,
            result: parsed.content,
            safetyLevel: SAFETY_LEVELS.SAFE,
            safetyReason: 'Task completed',
            tokensUsed: totalTokens,
            model: llmResult.model
          });

          // Store conversation summary in memory
          await this.memory.rememberConversation(
            `Agent completed: ${goal} → ${parsed.content.slice(0, 200)}`,
            { executionId, steps: steps.length, tokens: totalTokens }
          );

          return {
            success: true,
            result: parsed.content,
            steps,
            tokensUsed: totalTokens,
            executionId
          };
        }

        if (parsed.type === 'action') {
          // ACT: Execute tool
          steps.push({ iteration, type: 'thought', content: parsed.thought });
          steps.push({ iteration, type: 'action', tool: parsed.tool, params: parsed.params });

          const toolResult = await this._executeTool(parsed.tool, parsed.params, {
            deviceId,
            source,
            executionId
          });

          // OBSERVING: Add tool result to conversation
          steps.push({ iteration, type: 'observation', content: toolResult.result });

          if (toolResult.blocked || (toolResult.status && toolResult.status !== 'completed')) {
            const status = toolResult.blocked && toolResult.status === 'completed'
              ? 'failed'
              : toolResult.status || 'failed';
            return {
              success: false,
              status,
              result: toolResult.result,
              command: toolResult.command || null,
              steps,
              tokensUsed: totalTokens,
              executionId,
              error: toolResult.reason || status || 'tool_blocked'
            };
          }

          conversation.push({ role: 'assistant', content: response });
          conversation.push({
            role: 'user',
            content: `OBSERVATION: ${toolResult.result}\n\nContinue with the next step, or respond FINAL if done.`
          });

        } else {
          // Unknown response format — ask for clarification
          conversation.push({ role: 'assistant', content: response });
          conversation.push({
            role: 'user',
            content: 'Invalid format. Use THOUGHT/ACTION/PARAMS or FINAL format.'
          });
        }

      } catch (err) {
        steps.push({ iteration, type: 'error', content: err.message });

        // On error, try once more with error context
        conversation.push({
          role: 'user',
          content: `ERROR: ${err.message}. Try a different approach or respond FINAL with what you accomplished.`
        });

        if (iteration >= this.config.maxIterations - 1) {
          break;
        }
      }
    }

    // Max iterations reached
    const partialResult = steps.filter(s => s.type === 'final').pop()?.content ||
      'Reached maximum iterations without completing.';

    await this.safety.audit({
      action: 'agent_max_iterations',
      prompt: goal,
      source,
      deviceId,
      result: partialResult,
      safetyLevel: SAFETY_LEVELS.APPROVAL,
      safetyReason: `Max iterations (${this.config.maxIterations}) reached`,
      tokensUsed: totalTokens
    });

    return {
      success: false,
      result: partialResult,
      steps,
      tokensUsed: totalTokens,
      executionId,
      error: 'max_iterations'
    };
  }

  /**
   * Parse LLM response for action or final
   */
  _parseResponse(response) {
    const finalMatch = response.match(/FINAL:\s*(.+)/i);
    if (finalMatch) {
      return { type: 'final', content: finalMatch[1].trim() };
    }

    const actionMatch = response.match(/ACTION:\s*(\w+)/i);
    const paramsMatch = response.match(/PARAMS:\s*(\{[\s\S]*?\})\s*$/i);
    const thoughtMatch = response.match(/THOUGHT:\s*([\s\S]*?)(?=\nACTION:|$)/i);

    if (actionMatch) {
      let params = {};
      if (paramsMatch) {
        try {
          params = JSON.parse(paramsMatch[1]);
        } catch {
          // Try to fix common JSON issues
          try {
            params = JSON.parse(paramsMatch[1].replace(/'/g, '"'));
          } catch {
            params = {};
          }
        }
      }

      return {
        type: 'action',
        thought: thoughtMatch?.[1]?.trim() || '',
        tool: actionMatch[1],
        params
      };
    }

    // No recognized format — treat as thinking-only response
    return { type: 'unknown', content: response };
  }

  /**
   * Execute a tool with safety checks
   */
  async _executeTool(toolName, args, context) {
    const { deviceId, source, executionId } = context;

    // Validate tool exists
    if (!this.tools.has(toolName)) {
      return { success: false, result: `Unknown tool: ${toolName}`, blocked: true, reason: 'unknown_tool' };
    }

    // Validate arguments
    const validation = this.safety.validateToolCall(toolName, args);
    if (!validation.valid) {
      return { success: false, result: `Invalid arguments: ${validation.reason}`, blocked: true, reason: 'invalid_args' };
    }

    const tool = this.tools.get(toolName);

    // This autonomous loop has no approval grant or resume mechanism. Sensitive
    // tools must use /api/command and its explicit approval endpoint instead.
    if (tool.sensitive) {
      return {
        success: false,
        status: 'approval_required',
        result: `Approval required: ${toolName} was not executed. Submit the exact command through /api/command and approve it explicitly.`,
        blocked: true,
        reason: 'approval_required'
      };
    }

    // Execute tool based on category
    try {
      const result = await this._dispatchTool(toolName, args, context);
      return result;
    } catch (err) {
      return { success: false, result: `Tool error: ${err.message}`, blocked: false };
    }
  }

  /**
   * Dispatch tool execution to appropriate handler
   */
  async _dispatchTool(toolName, args, context) {
    const { deviceId } = context;

    switch (toolName) {
      // === PHONE TOOLS ===
      case 'open_app':
        return this._toolOpenApp(args, deviceId);
      case 'send_message':
        return this._toolSendMessage(args, deviceId);
      case 'make_call':
        return this._toolMakeCall(args, deviceId);
      case 'set_brightness':
        return this._toolSetBrightness(args, deviceId);
      case 'set_volume':
        return this._toolSetVolume(args, deviceId);
      case 'set_dnd':
        return this._toolSetDnd(args, deviceId);
      case 'set_alarm':
        return this._toolSetAlarm(args, deviceId);
      case 'set_timer':
        return this._toolSetTimer(args, deviceId);
      case 'media_control':
        return this._toolMediaControl(args, deviceId);
      case 'take_screenshot':
        return this._toolTakeScreenshot(deviceId);
      case 'take_photo':
        return this._toolTakePhoto(args, deviceId);
      case 'notify':
        return this._toolNotify(args, deviceId);
      case 'speak_tts':
        return this._toolSpeakTts(args, deviceId);
      case 'navigate_maps':
        return this._toolNavigateMaps(args, deviceId);

      // === CLOUD TOOLS ===
      case 'search_web':
        return this._toolSearchWeb(args);
      case 'fetch_url':
        return this._toolFetchUrl(args);
      case 'save_note':
        return this._toolSaveNote(args);
      case 'create_reminder':
        return this._toolCreateReminder(args, deviceId);
      case 'summarize_notifications':
        return this._toolSummarizeNotifications(deviceId);

      // === MEMORY TOOLS ===
      case 'remember_fact':
        return this._toolRememberFact(args);
      case 'recall_memories':
        return this._toolRecallMemories(args);

      // === SYSTEM TOOLS ===
      case 'get_device_state':
        return this._toolGetDeviceState(deviceId);
      case 'get_current_time':
        return this._toolGetCurrentTime();

      default:
        return { success: false, result: `Tool not implemented: ${toolName}`, blocked: true };
    }
  }

  // === TOOL IMPLEMENTATIONS ===

  async _toolOpenApp(args, deviceId) {
    // Queue action for device
    const action = {
      type: 'open_app',
      app: args.app,
      label: `Open ${args.app}`,
      requiresUnlock: true
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolSendMessage(args, deviceId) {
    const action = {
      type: 'send_message',
      app: args.app || 'WhatsApp',
      recipient: args.recipient,
      message: args.message,
      label: `Send message to ${args.recipient}`,
      requiresUnlock: true
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolMakeCall(args, deviceId) {
    const action = {
      type: 'make_call',
      recipient: args.recipient,
      label: `Call ${args.recipient}`,
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolSetBrightness(args, deviceId) {
    const action = {
      type: 'set_brightness',
      level: args.level,
      label: `Set brightness to ${args.level}%`,
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolSetVolume(args, deviceId) {
    const action = {
      type: 'set_volume',
      level: args.level,
      mode: args.mode || 'level',
      label: `Set volume to ${args.level}%`,
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolSetDnd(args, deviceId) {
    const action = {
      type: 'set_dnd',
      enabled: args.enabled,
      label: `DND ${args.enabled ? 'on' : 'off'}`,
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolSetAlarm(args, deviceId) {
    const action = {
      type: 'set_alarm',
      time: args.time,
      alarmLabel: args.label || 'Marcus Alarm',
      label: `Set alarm for ${args.time}`,
      requiresUnlock: true
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolSetTimer(args, deviceId) {
    const action = {
      type: 'set_timer',
      seconds: args.seconds,
      timerLabel: args.label || 'Marcus Timer',
      label: `Set timer for ${args.seconds}s`,
      requiresUnlock: true
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolMediaControl(args, deviceId) {
    const action = {
      type: 'media_control',
      command: args.command,
      label: `Media: ${args.command}`,
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolTakeScreenshot(deviceId) {
    const action = {
      type: 'take_screenshot',
      label: 'Take screenshot',
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolTakePhoto(args, deviceId) {
    const camera = args?.camera === 'back' ? 'back' : 'front';
    const action = {
      type: 'take_photo',
      camera,
      label: `Take photo with ${camera} camera`,
      requiresUnlock: true
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolNotify(args, deviceId) {
    const action = {
      type: 'notify',
      title: args.title || 'MARCUS',
      message: args.message,
      label: `Notify: ${args.message}`,
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolSpeakTts(args, deviceId) {
    const action = {
      type: 'speak_tts',
      text: args.text,
      label: `Speak: "${args.text}"`,
      requiresUnlock: false
    };

    return this._queueToolAction(action, deviceId);
  }

  async _toolNavigateMaps(args, deviceId) {
    const action = {
      type: 'navigate_maps',
      destination: args.destination,
      label: `Navigate to ${args.destination}`,
      requiresUnlock: true
    };

    return this._queueToolAction(action, deviceId);
  }

  async _queueToolAction(action, deviceId) {
    const command = await this._queueDeviceAction(action, deviceId);
    const status = command.status;
    const detail = status === 'queued'
      ? `Queued for the handset: ${action.label}. Not executed or verified yet.`
      : status === 'completed'
        ? `Android reported completed: ${action.label}. ${command.result_message || ''}`.trim()
        : `Command ${status}: ${action.label}. ${command.result_message || 'No completion was confirmed.'}`.trim();
    return { success: status === 'completed', status, command, result: detail };
  }

  async _toolSearchWeb(args) {
    // Simple web search using DuckDuckGo API (no key required)
    try {
      const url = `https://api.duckduckgo.com/?q=${encodeURIComponent(args.query)}&format=json&no_html=1&skip_disambig=1`;
      const res = await fetch(url, { signal: AbortSignal.timeout(3000) });
      const data = await res.json();

      const results = [];
      if (data.AbstractText) {
        results.push(data.AbstractText);
      }
      if (data.Answer) {
        results.push(data.Answer);
      }
      for (const topic of (data.RelatedTopics || []).slice(0, 3)) {
        if (topic.Text) results.push(topic.Text);
      }

      const resultText = results.length > 0
        ? results.join('\n---\n').slice(0, 1500)
        : `No results found for "${args.query}"`;

      return { success: true, result: resultText };
    } catch (err) {
      return { success: false, result: `Search failed: ${err.message}` };
    }
  }

  async _toolFetchUrl(args) {
    try {
      const res = await fetch(args.url, {
        signal: AbortSignal.timeout(5000),
        headers: { 'User-Agent': 'JarvisAgent/1.0' }
      });

      if (!res.ok) {
        return { success: false, result: `HTTP ${res.status}: ${res.statusText}` };
      }

      const text = await res.text();
      // Extract text content (simple HTML strip)
      const cleanText = text
        .replace(/<script[\s\S]*?<\/script>/gi, '')
        .replace(/<style[\s\S]*?<\/style>/gi, '')
        .replace(/<[^>]+>/g, ' ')
        .replace(/\s+/g, ' ')
        .trim()
        .slice(0, 2000);

      return { success: true, result: cleanText };
    } catch (err) {
      return { success: false, result: `Fetch failed: ${err.message}` };
    }
  }

  async _toolSaveNote(args) {
    try {
      const receipt = vaultReceipt(args.destination);
      if (!receipt.ok) return { success: false, result: receipt.detail };
      await this.store.createVaultEntry({
        id: `vault_${Date.now()}`,
        destination: receipt.destination,
        title: args.title,
        content: args.content
      });

      return { success: true, result: `Note saved: "${args.title}". ${receipt.detail}` };
    } catch (err) {
      return { success: false, result: `Save failed: ${err.message}` };
    }
  }

  async _toolCreateReminder(args, deviceId) {
    // Parse time expression (simplified)
    const now = new Date();
    let runAt;

    const lowerTime = args.time.toLowerCase();
    if (lowerTime.includes('tomorrow')) {
      runAt = new Date(now.getTime() + 24 * 60 * 60 * 1000);
      const timeMatch = args.time.match(/(\d{1,2})(?::(\d{2}))?\s*(am|pm)?/i);
      if (timeMatch) {
        let hour = parseInt(timeMatch[1]);
        const minute = parseInt(timeMatch[2] || '0');
        if (timeMatch[3]?.toLowerCase() === 'pm' && hour < 12) hour += 12;
        if (timeMatch[3]?.toLowerCase() === 'am' && hour === 12) hour = 0;
        runAt.setHours(hour, minute, 0, 0);
      }
    } else if (lowerTime.includes('in ')) {
      const match = lowerTime.match(/in (\d+) (minute|hour|day)/);
      if (match) {
        const qty = parseInt(match[1]);
        const unit = match[2];
        const ms = unit === 'minute' ? qty * 60000 : unit === 'hour' ? qty * 3600000 : qty * 86400000;
        runAt = new Date(now.getTime() + ms);
      }
    }

    if (!runAt) {
      runAt = new Date(now.getTime() + 60 * 60 * 1000); // Default: 1 hour
    }

    try {
      const task = await this.store.createTask({
        id: `task_${Date.now()}`,
        name: args.message.slice(0, 50),
        prompt: `[Agent Reminder] ${args.message}`,
        schedule_type: 'once',
        run_at: runAt.toISOString(),
        enabled: true,
        target_device_id: deviceId || 'auto',
        actions: [{
          type: 'reminder',
          label: args.message,
          message: args.message,
          requiresUnlock: false
        }]
      });

      return { success: true, result: `Reminder created for ${runAt.toLocaleString()}: "${args.message}"` };
    } catch (err) {
      return { success: false, result: `Reminder failed: ${err.message}` };
    }
  }

  async _toolSummarizeNotifications(deviceId) {
    try {
      const notifications = await this.store.listNotifications(20, deviceId);
      const unread = notifications.filter(n => !n.read);

      if (unread.length === 0) {
        return { success: true, result: 'No unread notifications.' };
      }

      const summary = unread.slice(0, 10).map(n =>
        `[${n.app}] ${n.sender || 'System'}: ${(n.text || '').slice(0, 80)}`
      ).join('\n');

      return { success: true, result: `${unread.length} unread notifications:\n${summary}` };
    } catch (err) {
      return { success: false, result: `Failed to summarize: ${err.message}` };
    }
  }

  async _toolRememberFact(args) {
    try {
      await this.memory.remember({
        type: args.type || 'fact',
        content: args.content,
        importance: args.importance || 7,
        tags: ['agent-extracted'],
        source: 'agent'
      });

      return { success: true, result: `Remembered: "${args.content.slice(0, 50)}..."` };
    } catch (err) {
      return { success: false, result: `Memory failed: ${err.message}` };
    }
  }

  async _toolRecallMemories(args) {
    try {
      const memories = await this.memory.recall(args.query, {
        limit: args.limit || 5
      });

      if (memories.length === 0) {
        return { success: true, result: 'No relevant memories found.' };
      }

      const summary = memories.map(m =>
        `- [${m.type}] ${m.content} (importance: ${m.importance})`
      ).join('\n');

      return { success: true, result: summary };
    } catch (err) {
      return { success: false, result: `Recall failed: ${err.message}` };
    }
  }

  async _toolGetDeviceState(deviceId) {
    try {
      const devices = await this.store.listDevices();
      const device = devices.find(d => d.id === deviceId) || devices[0];

      if (!device) {
        return { success: false, result: 'No device found.' };
      }

      const tel = device.telemetry || {};
      const state = {
        name: device.name,
        online: device.online,
        battery: tel.battery,
        locked: tel.locked,
        activeApp: tel.activeApp,
        dnd: tel.dnd,
        brightness: tel.brightness,
        wifi: tel.wifi
      };

      return { success: true, result: JSON.stringify(state) };
    } catch (err) {
      return { success: false, result: `State failed: ${err.message}` };
    }
  }

  async _toolGetCurrentTime() {
    const now = new Date();
    const ist = new Date(now.toLocaleString('en-US', { timeZone: 'Asia/Kolkata' }));
    return {
      success: true,
      result: `Current time: ${ist.toLocaleString('en-IN')} (IST)`
    };
  }

  /**
   * Queue action for device execution
   */
  async _queueDeviceAction(action, deviceId) {
    try {
      let targetDeviceId = deviceId && deviceId !== 'auto' ? deviceId : null;
      if (!targetDeviceId) {
        const devices = await this.store.listDevices();
        targetDeviceId = devices[0]?.device_id || devices[0]?.id || 'sim-pixel-9';
      }

      return await this.store.createCommand({
        id: `cmd_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
        prompt: `[Agent] ${action.label}`,
        summary: action.label,
        source: 'agent',
        device_id: targetDeviceId,
        device_name: 'Android Device',
        actions: [action],
        status: 'queued',
        result_message: 'Queued by agent'
      });

    } catch (err) {
      throw new Error(`Failed to queue action: ${err.message}`);
    }
  }

  /**
   * Get execution status
   */
  getExecution(executionId) {
    return this._executionState.get(executionId) || null;
  }

  /**
   * Get agent statistics
   */
  getStats() {
    return {
      maxIterations: this.config.maxIterations,
      availableTools: this.tools.list().length,
      safety: this.safety.getStats()
    };
  }
}

// Singleton agent
let agentInstance = null;

export function getAgent(store, config = null) {
  if (!agentInstance) {
    agentInstance = new AgentLoop(store, config || {});
  }
  return agentInstance;
}

export function resetAgent() {
  agentInstance = null;
}
