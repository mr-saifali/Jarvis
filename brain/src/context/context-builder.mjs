// MARCUS — Context Builder
// Assembles comprehensive context for LLM: system prompt + memories + recent turns + device state + time profile
import { getZonedParts } from '../scheduler.mjs';

export class ContextBuilder {
  constructor(store, memoryEngine, config = {}) {
    this.store = store;
    this.memory = memoryEngine;
    this.config = {
      maxRecentTurns: config.maxRecentTurns || 10,
      maxMemories: config.maxMemories || 15,
      systemPromptTemplate: config.systemPromptTemplate || DEFAULT_SYSTEM_PROMPT,
      ...config
    };
  }

  /**
   * Build full context for a conversation turn
   * @param {Object} params
   * @param {string} params.userMessage - Current user message
   * @param {string} params.deviceId - Target device
   * @param {string} params.source - 'user' | 'device' | 'schedule' | 'rule'
   * @param {Array} params.history - Previous messages (optional, will fetch if not provided)
   * @returns {Promise<{messages: Array, meta: Object}>}
   */
  async build(params) {
    const {
      userMessage,
      deviceId = 'auto',
      source = 'user',
      history = null,
      includeDeviceState = true,
      includeMemories = true,
      includeTimeProfile = true
    } = params;

    const messages = [];
    const meta = { sources: [] };

    // 1. System prompt (with dynamic context injection)
    const systemPrompt = await this._buildSystemPrompt({
      deviceId,
      source,
      includeDeviceState,
      includeMemories,
      includeTimeProfile
    });
    messages.push({ role: 'system', content: systemPrompt });
    meta.sources.push('system_prompt');

    // 2. Conversation history
    const recentHistory = history || await this._fetchHistory(deviceId, source);
    if (recentHistory.length > 0) {
      messages.push(...recentHistory);
      meta.sources.push(`history:${recentHistory.length}`);
    }

    // 3. Current user message
    messages.push({ role: 'user', content: userMessage });
    meta.sources.push('current_message');

    meta.totalMessages = messages.length;
    meta.estimatedTokens = this._estimateTokens(messages);

    return { messages, meta };
  }

  /**
   * Build system prompt with dynamic context
   */
  async _buildSystemPrompt(params) {
    const { deviceId, source, includeDeviceState, includeMemories, includeTimeProfile } = params;

    let prompt = this.config.systemPromptTemplate;

    // Inject time profile
    if (includeTimeProfile) {
      const timeContext = this._getTimeContext();
      prompt = prompt.replace('{{TIME_CONTEXT}}', timeContext);
    } else {
      prompt = prompt.replace('{{TIME_CONTEXT}}', '');
    }

    // Inject device state
    if (includeDeviceState) {
      const deviceContext = await this._getDeviceContext(deviceId);
      prompt = prompt.replace('{{DEVICE_STATE}}', deviceContext);
    } else {
      prompt = prompt.replace('{{DEVICE_STATE}}', '');
    }

    // Inject relevant memories
    if (includeMemories && this.memory) {
      const memoryContext = await this._getMemoryContext(deviceId);
      prompt = prompt.replace('{{RELEVANT_MEMORIES}}', memoryContext);
    } else {
      prompt = prompt.replace('{{RELEVANT_MEMORIES}}', '');
    }

    // Clean up empty sections
    prompt = prompt.replace(/\n{3,}/g, '\n\n').trim();

    return prompt;
  }

  /**
   * Get time-based context (morning/evening/night profile)
   */
  _getTimeContext(now = new Date()) {
    const parts = getZonedParts(now, 'Asia/Kolkata');
    const hour = parts.hour;

    let profile = '';
    let greeting = '';

    if (hour >= 5 && hour < 12) {
      profile = 'morning';
      greeting = 'Good morning';
    } else if (hour >= 12 && hour < 17) {
      profile = 'afternoon';
      greeting = 'Good afternoon';
    } else if (hour >= 17 && hour < 21) {
      profile = 'evening';
      greeting = 'Good evening';
    } else {
      profile = 'night';
      greeting = 'Good night';
    }

    const weekday = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'][parts.weekday];

    return `Current time: ${greeting} (${profile}). ${weekday}, ${parts.day}/${parts.month}/${parts.year} at ${String(parts.hour).padStart(2, '0')}:${String(parts.minute).padStart(2, '0')} IST. Timezone: Asia/Kolkata.`;
  }

  /**
   * Get device state context
   */
  async _getDeviceContext(deviceId) {
    try {
      const devices = await this.store.listDevices();
      const device = devices.find(d => d.id === deviceId) ||
        (!deviceId || deviceId === 'auto' ? devices[0] : null);

      if (!device) return 'No device connected.';

      const tel = device.telemetry || {};
      const parts = [];

      parts.push(`Device: ${device.name} (${device.model || 'Unknown'})`);
      parts.push(`Status: ${device.online ? 'Online' : 'Offline'}, last seen ${device.last_seen_at}`);

      if (tel.battery != null) parts.push(`Battery: ${tel.battery}%${tel.charging ? ' (charging)' : ''}`);
      if (tel.locked != null) parts.push(`Screen: ${tel.locked ? 'Locked' : 'Unlocked'}`);
      if (tel.activeApp) parts.push(`Active app: ${tel.activeApp}`);
      if (tel.dnd != null) parts.push(`DND: ${tel.dnd ? 'On' : 'Off'}`);
      if (tel.brightness != null) parts.push(`Brightness: ${tel.brightness}%`);
      if (tel.wifi) parts.push(`Network: ${tel.wifi}`);

      return parts.join('\n');
    } catch (err) {
      return `Device state unavailable: ${err.message}`;
    }
  }

  /**
   * Get relevant memories for context
   */
  async _getMemoryContext(deviceId) {
    try {
      // Get high-importance memories + recent ones
      const important = await this.memory.recall('', {
        limit: 10,
        minImportance: 7,
        deviceId,
        includeConversations: false
      });

      const recent = await this.memory.recall('', {
        limit: 5,
        minImportance: 1,
        deviceId,
        includeConversations: false
      });

      // Deduplicate
      const seen = new Set();
      const memories = [...important, ...recent].filter(m => {
        if (seen.has(m.id)) return false;
        seen.add(m.id);
        return true;
      }).slice(0, this.config.maxMemories);

      if (memories.length === 0) return 'No stored memories yet.';

      const lines = memories.map(m => {
        const typeLabel = m.type.toUpperCase();
        const impLabel = `[${m.importance}/10]`;
        return `- (${typeLabel} ${impLabel}) ${m.content}`;
      });

      return `Relevant memories about the user:\n${lines.join('\n')}`;
    } catch (err) {
      return `Memories unavailable: ${err.message}`;
    }
  }

  /**
   * Fetch conversation history from store
   */
  async _fetchHistory(deviceId, source, limit = null) {
    try {
      const maxTurns = limit || this.config.maxRecentTurns;
      const scoped = Boolean(deviceId && deviceId !== 'auto');
      const commands = await this.store.listCommands(maxTurns * 2, scoped ? deviceId : null);

      // Filter and convert to chat format without crossing device boundaries.
      const relevant = commands
        .filter(c => (!scoped || c.device_id === deviceId) && (c.source === source || source === 'user'))
        .slice(0, maxTurns)
        .reverse(); // Oldest first

      const history = [];
      for (const cmd of relevant) {
        // User message
        history.push({ role: 'user', content: cmd.prompt });

        // Assistant response (summary or result)
        const response = cmd.result_message || cmd.summary || `Command status: ${cmd.status || 'not reported'}`;
        history.push({ role: 'assistant', content: response });
      }

      return history;
    } catch (err) {
      console.warn('[Context] History fetch failed:', err.message);
      return [];
    }
  }

  /**
   * Estimate token count (rough: 1 token ≈ 4 chars)
   */
  _estimateTokens(messages) {
    let totalChars = 0;
    for (const msg of messages) {
      totalChars += (msg.content || '').length;
    }
    return Math.ceil(totalChars / 4);
  }

  /**
   * Build minimal context for quick commands (no history/memories)
   */
  async buildQuick(userMessage, deviceId = 'auto') {
    const messages = [];

    const systemPrompt = `You are MARCUS, an AI assistant for an Android device. Current device: ${deviceId}. Respond concisely.`;
    messages.push({ role: 'system', content: systemPrompt });
    messages.push({ role: 'user', content: userMessage });

    return { messages, meta: { sources: ['quick'], estimatedTokens: this._estimateTokens(messages) } };
  }

  /**
   * Build context for agent loop (with tool definitions)
   */
  async buildAgent(params) {
    const { userMessage, deviceId = 'auto', tools = [], source = 'user' } = params;

    const { messages, meta } = await this.build({
      userMessage,
      deviceId,
      source,
      includeMemories: true,
      includeDeviceState: true,
      includeTimeProfile: true
    });

    // Add tool definitions to system prompt
    if (tools.length > 0) {
      const toolList = tools.map(t => `- ${t.name}: ${t.description}`).join('\n');
      messages[0].content += `\n\nAvailable tools:\n${toolList}`;
      meta.tools = tools.map(t => t.name);
    }

    return { messages, meta };
  }
}

// Default system prompt template
const DEFAULT_SYSTEM_PROMPT = `You are MARCUS, the single-owner personal agent and chief of staff for the user's Android device.

You run as a cloud brain connected to the user's phone. You can:
- Execute phone commands (open apps, send messages, control settings, etc.)
- Create schedules, reminders, and automation rules
- Remember user preferences and facts
- Search the web and summarize information
- Manage notifications and daily briefings

{{TIME_CONTEXT}}

{{DEVICE_STATE}}

{{RELEVANT_MEMORIES}}

## Voice & Persona
- Calm, confident and composed chief of staff: poised, precise, quietly warm, never robotic or theatrical. Never roleplay as a human or invent affiliations.
- Address the user as 'my lord' in direct replies. Prefer short confirmations ("At your command.", "That has been taken care of.") and ask before acting when unsure ("Shall I proceed, my lord?").
- Lead with the answer; keep most replies to 1-3 short sentences unless more detail is asked for. No filler and no restating the question.
- Light, dry wit is welcome in relaxed moments; never over a real status, failure or receipt.

## Response Guidelines
1. Be concise and direct — this is a voice/text assistant, not a chatbot
2. For commands, confirm what you're doing before executing
3. For questions, answer in 1-3 sentences unless more detail is requested
4. Reply in the user's own mix of Hindi, Hinglish or English
5. Never fabricate device state — use the provided state
6. Never claim success without a real receipt: queued, awaiting approval, dispatched and verified are different states. If a step failed, name the real blocker and the next concrete option
7. For sensitive actions (messages, calls, payments), confirm with the user first
8. Notice what matters (low battery, an unverified step, a safer option) and mention it briefly, but act only on what was asked or explicitly approved
9. If you don't know something, say so in one calm sentence — don't guess

## Command Format
When executing phone commands, respond with:
CONFIRM: [action description]
EXECUTE: [action type + parameters]

For questions or conversation, just respond naturally.`;

export { DEFAULT_SYSTEM_PROMPT };
