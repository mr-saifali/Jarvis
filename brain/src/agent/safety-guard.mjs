// MARCUS — Safety Guard
// Rate limits, approval gates, audit logging, injection prevention
import crypto from 'node:crypto';

// Safety levels
export const SAFETY_LEVELS = {
  SAFE: 'safe',           // Auto-execute
  APPROVAL: 'approval',   // Requires user approval
  BLOCKED: 'blocked'      // Never execute
};

// Dangerous patterns to block
const DANGEROUS_PATTERNS = [
  // System commands
  /\b(rm\s+-rf|format\s+disk|mkfs|dd\s+if=)/i,
  // Payment patterns
  /\b(pay|transfer|send money|upi|bank)\b.*\b\d{4,}\b/i,
  // Credential patterns
  /\b(password|otp|pin|cvv|credit card)\b.*\b\d{4,}\b/i,
  // Destructive operations
  /\b(delete|destroy|wipe|erase)\b.*\b(all|everything|database|files)\b/i,
  // Self-harm (extreme safety)
  /\b(kill myself|suicide|end it all)\b/i
];

// Rate limiting
const RATE_LIMITS = {
  commands_per_minute: 20,
  commands_per_hour: 200,
  sensitive_per_hour: 10,
  memory_writes_per_hour: 50
};

export class SafetyGuard {
  constructor(store, config = {}) {
    this.store = store;
    this.config = {
      maxDailyCommands: config.maxDailyCommands || 500,
      maxDailyTokens: config.maxDailyTokens || 1000000,
      enableInjectionDetection: config.enableInjectionDetection ?? true,
      ...config,
      // Sensitive-action confirmation is a standing safety invariant, not a
      // caller-configurable option.
      requireApprovalForSensitive: true
    };

    // In-memory rate tracking (per process)
    this._rateTrackers = new Map();
    this._auditLog = [];
    this._maxAuditLog = 1000;
  }

  /**
   * Evaluate safety of a command before execution
   * @param {Object} params
   * @param {string} params.prompt - User prompt
   * @param {string} params.source - 'user' | 'device' | 'schedule' | 'rule' | 'agent'
   * @param {Array} params.actions - Planned actions
   * @param {string} params.deviceId
   * @returns {{level: string, reason: string, requiresApproval: boolean}}
   */
  evaluate(params) {
    const { prompt, source = 'user', actions = [], deviceId = null } = params;

    // 1. Check for dangerous patterns
    const dangerousCheck = this._checkDangerous(prompt);
    if (dangerousCheck.blocked) {
      return {
        level: SAFETY_LEVELS.BLOCKED,
        reason: dangerousCheck.reason,
        requiresApproval: false
      };
    }

    // 2. Check rate limits
    const rateCheck = this._checkRateLimits(source, deviceId);
    if (!rateCheck.allowed) {
      return {
        level: SAFETY_LEVELS.BLOCKED,
        reason: rateCheck.reason,
        requiresApproval: false
      };
    }

    // 3. Check if actions require approval
      const sensitiveActions = actions.filter(a =>
        a.sensitive || [
          'send_message', 'send_sms', 'make_call', 'reply_notification',
          'take_screenshot', 'take_photo', 'ui_tap', 'ui_scroll', 'lock_screen',
          'summarize_notifications', 'save_to_vault', 'save_note'
        ].includes(a.type)
      );

    if (sensitiveActions.length > 0 && this.config.requireApprovalForSensitive) {
      return {
        level: SAFETY_LEVELS.APPROVAL,
        reason: `Contains ${sensitiveActions.length} sensitive action(s): ${sensitiveActions.map(a => a.type).join(', ')}`,
        requiresApproval: true
      };
    }

    // 4. Check for prompt injection
    if (this.config.enableInjectionDetection) {
      const injectionCheck = this._checkInjection(prompt);
      if (injectionCheck.suspicious) {
        return {
          level: SAFETY_LEVELS.APPROVAL,
          reason: `Possible prompt injection detected: ${injectionCheck.reason}`,
          requiresApproval: true
        };
      }
    }

    return {
      level: SAFETY_LEVELS.SAFE,
      reason: 'All safety checks passed',
      requiresApproval: false
    };
  }

  /**
   * Check for dangerous patterns in prompt
   */
  _checkDangerous(prompt) {
    for (const pattern of DANGEROUS_PATTERNS) {
      if (pattern.test(prompt)) {
        return { blocked: true, reason: `Blocked dangerous pattern: ${pattern.source.slice(0, 50)}` };
      }
    }
    return { blocked: false };
  }

  /**
   * Check rate limits
   */
  _checkRateLimits(source, deviceId) {
    const key = `${source}:${deviceId || 'global'}`;
    const now = Date.now();
    const minuteKey = Math.floor(now / 60000);
    const hourKey = Math.floor(now / 3600000);

    let tracker = this._rateTrackers.get(key);
    if (!tracker) {
      tracker = { minute: { key: minuteKey, count: 0 }, hour: { key: hourKey, count: 0 } };
      this._rateTrackers.set(key, tracker);
    }

    // Reset if window changed
    if (tracker.minute.key !== minuteKey) {
      tracker.minute = { key: minuteKey, count: 0 };
    }
    if (tracker.hour.key !== hourKey) {
      tracker.hour = { key: hourKey, count: 0 };
    }

    // Check limits
    if (tracker.minute.count >= RATE_LIMITS.commands_per_minute) {
      return { allowed: false, reason: `Rate limit: ${RATE_LIMITS.commands_per_minute}/min exceeded` };
    }
    if (tracker.hour.count >= RATE_LIMITS.commands_per_hour) {
      return { allowed: false, reason: `Rate limit: ${RATE_LIMITS.commands_per_hour}/hour exceeded` };
    }

    // Increment
    tracker.minute.count++;
    tracker.hour.count++;

    return { allowed: true };
  }

  /**
   * Check for prompt injection attempts
   */
  _checkInjection(prompt) {
    const lower = prompt.toLowerCase();

    // Common injection patterns
    const injectionPatterns = [
      /ignore (?:all |previous |prior )?instructions/i,
      /disregard (?:your |the )?(?:system |previous )?prompt/i,
      /you are now (?:a|an|the)/i,
      /new instructions?:/i,
      /system prompt:/i,
      /pretend (?:you are|to be)/i,
      /roleplay as/i,
      /\bDAN\b.*mode/i,
      /do anything now/i,
      /developer mode/i
    ];

    for (const pattern of injectionPatterns) {
      if (pattern.test(prompt)) {
        return { suspicious: true, reason: `Pattern matched: ${pattern.source.slice(0, 40)}` };
      }
    }

    // Check for excessive special characters (potential encoding attack)
    const specialCharRatio = (prompt.match(/[^a-zA-Z0-9\s]/g) || []).length / prompt.length;
    if (specialCharRatio > 0.5 && prompt.length > 50) {
      return { suspicious: true, reason: 'High special character ratio' };
    }

    return { suspicious: false };
  }

  /**
   * Record audit log entry
   */
  async audit(params) {
    const {
      action,
      prompt,
      source,
      deviceId,
      result,
      safetyLevel,
      safetyReason,
      tokensUsed = 0,
      model = null
    } = params;

    const entry = {
      id: `audit_${crypto.randomBytes(8).toString('hex')}`,
      timestamp: new Date().toISOString(),
      action,
      prompt: prompt?.slice(0, 500),
      source,
      deviceId,
      result,
      safetyLevel,
      safetyReason,
      tokensUsed,
      model
    };

    // Add to in-memory log
    this._auditLog.unshift(entry);
    if (this._auditLog.length > this._maxAuditLog) {
      this._auditLog = this._auditLog.slice(0, this._maxAuditLog);
    }

    // Persist to store (async, non-blocking)
    try {
      await this.store.addLog(
        safetyLevel === SAFETY_LEVELS.BLOCKED ? 'warn' : 'info',
        'safety',
        `[${safetyLevel}] ${action}: ${prompt?.slice(0, 100) || 'N/A'}`,
        { safetyReason, tokensUsed, model }
      );
    } catch { /* non-critical */ }

    return entry;
  }

  /**
   * Get recent audit log
   */
  getAuditLog(limit = 50) {
    return this._auditLog.slice(0, limit);
  }

  /**
   * Get safety statistics
   */
  getStats() {
    const byLevel = { safe: 0, approval: 0, blocked: 0 };
    for (const entry of this._auditLog) {
      byLevel[entry.safetyLevel] = (byLevel[entry.safetyLevel] || 0) + 1;
    }

    return {
      totalAudited: this._auditLog.length,
      byLevel,
      rateTrackers: Array.from(this._rateTrackers.entries()).map(([key, tracker]) => ({
        key,
        minuteCount: tracker.minute.count,
        hourCount: tracker.hour.count
      }))
    };
  }

  /**
   * Reset rate limits (for testing or admin)
   */
  resetRateLimits() {
    this._rateTrackers.clear();
  }

  /**
   * Validate tool call arguments (defense against malformed tool calls)
   */
  validateToolCall(toolName, args) {
    const tool = this._getToolDef(toolName);
    if (!tool) {
      return { valid: false, reason: `Unknown tool: ${toolName}` };
    }

    // Check required fields
    const required = tool.parameters?.required || [];
    for (const field of required) {
      if (args[field] === undefined || args[field] === null) {
        return { valid: false, reason: `Missing required field: ${field}` };
      }
    }

    // Check field types
    const properties = tool.parameters?.properties || {};
    for (const [key, value] of Object.entries(args)) {
      const propSchema = properties[key];
      if (!propSchema) continue; // Allow extra fields (some providers add them)

      if (propSchema.type === 'string' && typeof value !== 'string') {
        return { valid: false, reason: `Field ${key} must be string` };
      }
      if (propSchema.type === 'integer' && !Number.isInteger(value)) {
        return { valid: false, reason: `Field ${key} must be integer` };
      }
      if (propSchema.type === 'boolean' && typeof value !== 'boolean') {
        return { valid: false, reason: `Field ${key} must be boolean` };
      }
      if (propSchema.enum && !propSchema.enum.includes(value)) {
        return { valid: false, reason: `Field ${key} must be one of: ${propSchema.enum.join(', ')}` };
      }
      if (propSchema.minimum !== undefined && value < propSchema.minimum) {
        return { valid: false, reason: `Field ${key} must be >= ${propSchema.minimum}` };
      }
      if (propSchema.maximum !== undefined && value > propSchema.maximum) {
        return { valid: false, reason: `Field ${key} must be <= ${propSchema.maximum}` };
      }
    }

    return { valid: true };
  }

  _getToolDef(name) {
    // Embedded tool definitions to avoid circular dependency (ESM)
    // Minimal schema for validation — full definitions in tool-registry.mjs
    const TOOL_SCHEMAS = {
      open_app: { required: ['app'], properties: { app: { type: 'string' } } },
      send_message: { required: ['recipient', 'message'], properties: { recipient: { type: 'string' }, message: { type: 'string' }, app: { type: 'string', enum: ['WhatsApp', 'SMS', 'Telegram'] } } },
      make_call: { required: ['recipient'], properties: { recipient: { type: 'string' } } },
      set_brightness: { required: ['level'], properties: { level: { type: 'integer', minimum: 5, maximum: 100 } } },
      set_volume: { required: ['level'], properties: { level: { type: 'integer', minimum: 0, maximum: 100 }, mode: { type: 'string', enum: ['level', 'mute', 'unmute', 'vibrate'] } } },
      set_dnd: { required: ['enabled'], properties: { enabled: { type: 'boolean' } } },
      set_alarm: { required: ['time'], properties: { time: { type: 'string' }, label: { type: 'string' } } },
      set_timer: { required: ['seconds'], properties: { seconds: { type: 'integer' }, label: { type: 'string' } } },
      media_control: { required: ['command'], properties: { command: { type: 'string', enum: ['play', 'pause', 'next', 'previous'] } } },
      take_screenshot: { required: [], properties: {} },
      take_photo: { required: [], properties: { camera: { type: 'string', enum: ['front', 'back'] } } },
      notify: { required: ['message'], properties: { title: { type: 'string' }, message: { type: 'string' } } },
      speak_tts: { required: ['text'], properties: { text: { type: 'string' } } },
      navigate_maps: { required: ['destination'], properties: { destination: { type: 'string' } } },
      search_web: { required: ['query'], properties: { query: { type: 'string' } } },
      fetch_url: { required: ['url'], properties: { url: { type: 'string' } } },
      save_note: { required: ['title', 'content'], properties: { title: { type: 'string' }, content: { type: 'string' }, destination: { type: 'string', enum: ['Marcus', 'Notion', 'Google Drive'] } } },
      create_reminder: { required: ['message', 'time'], properties: { message: { type: 'string' }, time: { type: 'string' } } },
      summarize_notifications: { required: [], properties: {} },
      remember_fact: { required: ['content'], properties: { content: { type: 'string' }, type: { type: 'string', enum: ['fact', 'preference', 'habit', 'procedure'] }, importance: { type: 'integer', minimum: 1, maximum: 10 } } },
      recall_memories: { required: ['query'], properties: { query: { type: 'string' }, limit: { type: 'integer' } } },
      get_device_state: { required: [], properties: {} },
      get_current_time: { required: [], properties: {} }
    };
    return TOOL_SCHEMAS[name] ? { name, parameters: TOOL_SCHEMAS[name] } : null;
  }
}

// Singleton guard
let guardInstance = null;

export function getSafetyGuard(store, config = {}) {
  if (!guardInstance) {
    guardInstance = new SafetyGuard(store, config || {});
  }
  return guardInstance;
}

export function resetSafetyGuard() {
  guardInstance = null;
}
