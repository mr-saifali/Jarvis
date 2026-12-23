// MARCUS — Tool Registry
// Defines all tools the agent can call — unified schema across providers
import crypto from 'node:crypto';

// Tool categories
export const TOOL_CATEGORIES = {
  PHONE: 'phone',
  CLOUD: 'cloud',
  MEMORY: 'memory',
  WEB: 'web',
  SYSTEM: 'system'
};

// Tool definitions (OpenAI/Anthropic compatible schema)
const TOOLS = [
  // === PHONE TOOLS ===
  {
    name: 'open_app',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Open an application on the user\'s Android phone',
    parameters: {
      type: 'object',
      properties: {
        app: { type: 'string', description: 'App name (e.g., WhatsApp, Spotify, Chrome)' }
      },
      required: ['app']
    },
    requiresUnlock: true,
    sensitive: false
  },
  {
    name: 'send_message',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Send a message via WhatsApp or SMS to a recipient',
    parameters: {
      type: 'object',
      properties: {
        recipient: { type: 'string', description: 'Recipient name or phone number' },
        message: { type: 'string', description: 'Message text to send' },
        app: { type: 'string', enum: ['WhatsApp', 'SMS', 'Telegram'], description: 'Messaging app' }
      },
      required: ['recipient', 'message']
    },
    requiresUnlock: true,
    sensitive: true
  },
  {
    name: 'make_call',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Make a phone call to a recipient',
    parameters: {
      type: 'object',
      properties: {
        recipient: { type: 'string', description: 'Recipient name or phone number' }
      },
      required: ['recipient']
    },
    requiresUnlock: false,
    sensitive: true
  },
  {
    name: 'set_brightness',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Set screen brightness level',
    parameters: {
      type: 'object',
      properties: {
        level: { type: 'integer', minimum: 5, maximum: 100, description: 'Brightness percentage (5-100)' }
      },
      required: ['level']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'set_volume',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Set media volume level',
    parameters: {
      type: 'object',
      properties: {
        level: { type: 'integer', minimum: 0, maximum: 100, description: 'Volume percentage (0-100)' },
        mode: { type: 'string', enum: ['level', 'mute', 'unmute', 'vibrate'], description: 'Volume mode' }
      },
      required: ['level']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'set_dnd',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Enable or disable Do Not Disturb mode',
    parameters: {
      type: 'object',
      properties: {
        enabled: { type: 'boolean', description: 'true to enable DND, false to disable' }
      },
      required: ['enabled']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'set_alarm',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Set an alarm at a specific time',
    parameters: {
      type: 'object',
      properties: {
        time: { type: 'string', description: 'Alarm time in 24h format HH:MM' },
        label: { type: 'string', description: 'Alarm label' }
      },
      required: ['time']
    },
    requiresUnlock: true,
    sensitive: false
  },
  {
    name: 'set_timer',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Start a countdown timer',
    parameters: {
      type: 'object',
      properties: {
        seconds: { type: 'integer', description: 'Timer duration in seconds' },
        label: { type: 'string', description: 'Timer label' }
      },
      required: ['seconds']
    },
    requiresUnlock: true,
    sensitive: false
  },
  {
    name: 'media_control',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Control media playback (play, pause, next, previous)',
    parameters: {
      type: 'object',
      properties: {
        command: { type: 'string', enum: ['play', 'pause', 'next', 'previous'], description: 'Media command' }
      },
      required: ['command']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'take_screenshot',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Take a screenshot of the current screen',
    parameters: { type: 'object', properties: {} },
    requiresUnlock: false,
    sensitive: true
  },
  {
    name: 'take_photo',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Take a photo with the phone camera (front selfie by default, or back camera) and save it to the gallery',
    parameters: {
      type: 'object',
      properties: {
        camera: { type: 'string', enum: ['front', 'back'], description: 'Which camera to use (default front)' }
      }
    },
    requiresUnlock: true,
    sensitive: true
  },
  {
    name: 'notify',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Show a notification on the phone',
    parameters: {
      type: 'object',
      properties: {
        title: { type: 'string', description: 'Notification title' },
        message: { type: 'string', description: 'Notification message' }
      },
      required: ['message']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'speak_tts',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Speak text aloud using phone TTS',
    parameters: {
      type: 'object',
      properties: {
        text: { type: 'string', description: 'Text to speak aloud' }
      },
      required: ['text']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'navigate_maps',
    category: TOOL_CATEGORIES.PHONE,
    description: 'Open Google Maps navigation to a destination',
    parameters: {
      type: 'object',
      properties: {
        destination: { type: 'string', description: 'Destination address or place name' }
      },
      required: ['destination']
    },
    requiresUnlock: true,
    sensitive: false
  },

  // === CLOUD TOOLS ===
  {
    name: 'search_web',
    category: TOOL_CATEGORIES.CLOUD,
    description: 'Search the web for current information',
    parameters: {
      type: 'object',
      properties: {
        query: { type: 'string', description: 'Search query' }
      },
      required: ['query']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'fetch_url',
    category: TOOL_CATEGORIES.CLOUD,
    description: 'Fetch content from a URL',
    parameters: {
      type: 'object',
      properties: {
        url: { type: 'string', description: 'URL to fetch' }
      },
      required: ['url']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'save_note',
    category: TOOL_CATEGORIES.CLOUD,
    description: 'Save a note to the Marcus vault',
    parameters: {
      type: 'object',
      properties: {
        title: { type: 'string', description: 'Note title' },
        content: { type: 'string', description: 'Note content' },
        destination: { type: 'string', enum: ['Marcus', 'Notion', 'Google Drive'], description: 'Storage destination' }
      },
      required: ['title', 'content']
    },
    requiresUnlock: false,
    sensitive: true
  },
  {
    name: 'create_reminder',
    category: TOOL_CATEGORIES.CLOUD,
    description: 'Create a scheduled reminder',
    parameters: {
      type: 'object',
      properties: {
        message: { type: 'string', description: 'Reminder message' },
        time: { type: 'string', description: 'Reminder time (e.g., "tomorrow 8am", "in 30 minutes")' }
      },
      required: ['message', 'time']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'summarize_notifications',
    category: TOOL_CATEGORIES.CLOUD,
    description: 'Summarize recent unread notifications',
    parameters: { type: 'object', properties: {} },
    requiresUnlock: false,
    sensitive: true
  },

  // === MEMORY TOOLS ===
  {
    name: 'remember_fact',
    category: TOOL_CATEGORIES.MEMORY,
    description: 'Store a fact or preference about the user for future reference',
    parameters: {
      type: 'object',
      properties: {
        content: { type: 'string', description: 'The fact or preference to remember' },
        type: { type: 'string', enum: ['fact', 'preference', 'habit', 'procedure'], description: 'Memory type' },
        importance: { type: 'integer', minimum: 1, maximum: 10, description: 'Importance score (1-10)' }
      },
      required: ['content']
    },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'recall_memories',
    category: TOOL_CATEGORIES.MEMORY,
    description: 'Search stored memories about the user',
    parameters: {
      type: 'object',
      properties: {
        query: { type: 'string', description: 'What to search for' },
        limit: { type: 'integer', description: 'Max results (default 5)' }
      },
      required: ['query']
    },
    requiresUnlock: false,
    sensitive: false
  },

  // === SYSTEM TOOLS ===
  {
    name: 'get_device_state',
    category: TOOL_CATEGORIES.SYSTEM,
    description: 'Get current device status (battery, screen, active app, etc.)',
    parameters: { type: 'object', properties: {} },
    requiresUnlock: false,
    sensitive: false
  },
  {
    name: 'get_current_time',
    category: TOOL_CATEGORIES.SYSTEM,
    description: 'Get current date and time',
    parameters: { type: 'object', properties: {} },
    requiresUnlock: false,
    sensitive: false
  }
];

export class ToolRegistry {
  constructor(config = {}) {
    this.tools = new Map();
    this.config = config || {};
    this._loadTools();
  }

  _loadTools() {
    for (const tool of TOOLS) {
      this.tools.set(tool.name, tool);
    }
  }

  /**
   * Get tool definition by name
   */
  get(name) {
    return this.tools.get(name) || null;
  }

  /**
   * List all tools (optionally filtered by category)
   */
  list(category = null) {
    const all = Array.from(this.tools.values());
    if (!category) return all;
    return all.filter(t => t.category === category);
  }

  /**
   * Get tools in provider-compatible format
   * @param {string} provider - 'openai' | 'anthropic' | 'gemini' | 'openrouter'
   * @param {string[]} names - Optional filter to specific tool names
   */
  forProvider(provider, names = null) {
    let tools = names
      ? names.map(n => this.tools.get(n)).filter(Boolean)
      : this.list();

    switch (provider) {
      case 'anthropic':
        return tools.map(t => ({
          name: t.name,
          description: t.description,
          input_schema: t.parameters
        }));

      case 'gemini':
        return tools.map(t => ({
          name: t.name,
          description: t.description,
          parameters: t.parameters
        }));

      case 'openai':
      case 'openrouter':
      default:
        return tools.map(t => ({
          type: 'function',
          function: {
            name: t.name,
            description: t.description,
            parameters: t.parameters
          }
        }));
    }
  }

  /**
   * Get tool names for prompt injection
   */
  names() {
    return Array.from(this.tools.keys());
  }

  /**
   * Check if a tool exists
   */
  has(name) {
    return this.tools.has(name);
  }

  /**
   * Get sensitive tools (require approval)
   */
  sensitiveTools() {
    return this.list().filter(t => t.sensitive);
  }

  /**
   * Get tools that require unlock
   */
  unlockRequiredTools() {
    return this.list().filter(t => t.requiresUnlock);
  }
}

// Singleton registry
let registryInstance = null;

export function getToolRegistry(config = null) {
  if (!registryInstance) {
    registryInstance = new ToolRegistry(config);
  }
  return registryInstance;
}

export function resetToolRegistry() {
  registryInstance = null;
}

export { TOOLS };
