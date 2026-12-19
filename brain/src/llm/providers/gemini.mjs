// MARCUS — Google Gemini Provider (Flash / Pro)
// Speed tasks, fallback, already integrated for workflows
import { guardedFetch } from '../spending-guard.mjs';

const PROVIDER = 'gemini';
const DEFAULT_BASE_URL = 'https://generativelanguage.googleapis.com/v1beta/models';

export class GeminiProvider {
  constructor({ apiKey, model, baseUrl = DEFAULT_BASE_URL, spendingGuard = null, env = process.env }) {
    if (!apiKey) throw new Error('Gemini API key required');
    if (!model) throw new Error('Gemini explicit model required');
    this.apiKey = apiKey;
    this.model = model;
    const normalizedBaseUrl = String(baseUrl || DEFAULT_BASE_URL).replace(/\/+$/, '');
    this.baseUrl = normalizedBaseUrl.endsWith('/models')
      ? normalizedBaseUrl
      : `${normalizedBaseUrl}/models`;
    this.provider = PROVIDER;
    this.spendingGuard = spendingGuard;
    this.env = env;
  }

  get name() { return PROVIDER; }

  _fetch(url, options, task = 'general') {
    return guardedFetch(url, options, {
      provider: PROVIDER,
      model: this.model,
      baseUrl: this.baseUrl,
      task,
      spendingGuard: this.spendingGuard,
      env: this.env
    });
  }

  /**
   * Unified chat interface — Gemini format
   */
  async chat(messages, options = {}) {
    const {
      temperature = 0.7,
      maxTokens = 4096,
      tools = null,
      responseSchema = null
    } = options;

    // Convert unified messages to Gemini format
    const systemMsg = messages.find(m => m.role === 'system');
    const contents = messages
      .filter(m => m.role !== 'system')
      .map(m => ({
        role: m.role === 'assistant' ? 'model' : 'user',
        parts: [{ text: m.content }]
      }));

    const body = {
      contents,
      generationConfig: {
        temperature,
        maxOutputTokens: maxTokens
      }
    };

    if (systemMsg) {
      body.systemInstruction = { parts: [{ text: systemMsg.content }] };
    }

    if (responseSchema) {
      body.generationConfig.responseSchema = responseSchema;
      body.generationConfig.responseMimeType = 'application/json';
    }

    if (tools && tools.length > 0) {
      body.tools = [{
        functionDeclarations: tools.map(t => ({
          name: t.name,
          description: t.description,
          parameters: t.parameters || { type: 'object', properties: {} }
        }))
      }];
    }

    const url = `${this.baseUrl}/${this.model}:generateContent`;
    const res = await this._fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-goog-api-key': this.apiKey
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(60000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw new Error(`Gemini ${res.status}: ${errText}`);
    }

    const data = await res.json();
    const candidate = data.candidates?.[0];
    const content = candidate?.content?.parts?.map(p => p.text || '').join('') || '';

    return {
      content,
      model: this.model,
      usage: data.usageMetadata || {},
      finishReason: candidate?.finishReason,
      provider: PROVIDER
    };
  }

  /**
   * Streaming chat
   */
  async *chatStream(messages, options = {}) {
    const { temperature = 0.7, maxTokens = 4096 } = options;

    const systemMsg = messages.find(m => m.role === 'system');
    const contents = messages
      .filter(m => m.role !== 'system')
      .map(m => ({
        role: m.role === 'assistant' ? 'model' : 'user',
        parts: [{ text: m.content }]
      }));

    const body = {
      contents,
      generationConfig: { temperature, maxOutputTokens: maxTokens }
    };

    if (systemMsg) {
      body.systemInstruction = { parts: [{ text: systemMsg.content }] };
    }

    const url = `${this.baseUrl}/${this.model}:streamGenerateContent?alt=sse`;
    const res = await this._fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-goog-api-key': this.apiKey
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(120000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw new Error(`Gemini ${res.status}: ${errText}`);
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';

    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });

        const lines = buffer.split('\n');
        buffer = lines.pop() || '';

        for (const line of lines) {
          if (!line.startsWith('data: ')) continue;
          const payload = line.slice(6);

          try {
            const event = JSON.parse(payload);
            const parts = event.candidates?.[0]?.content?.parts || [];
            for (const part of parts) {
              if (part.text) yield part.text;
            }
          } catch { /* skip */ }
        }
      }
    } finally {
      reader.releaseLock();
    }
  }

  /**
   * Tool use — Gemini function calling
   */
  async toolUse(messages, tools, options = {}) {
    const result = await this.chat(messages, { ...options, tools });

    // Parse function calls from Gemini response
    // Note: Gemini returns functionCall parts, need to re-fetch for full parsing
    const url = `${this.baseUrl}/${this.model}:generateContent`;
    const systemMsg = messages.find(m => m.role === 'system');
    const contents = messages
      .filter(m => m.role !== 'system')
      .map(m => ({
        role: m.role === 'assistant' ? 'model' : 'user',
        parts: [{ text: m.content }]
      }));

    const body = {
      contents,
      generationConfig: { temperature: options.temperature || 0.7 },
      tools: [{
        functionDeclarations: tools.map(t => ({
          name: t.name,
          description: t.description,
          parameters: t.parameters || { type: 'object', properties: {} }
        }))
      }]
    };

    if (systemMsg) body.systemInstruction = { parts: [{ text: systemMsg.content }] };

    const res = await this._fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-goog-api-key': this.apiKey
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(60000)
    }, options.taskType || 'general');

    const toolCalls = [];
    if (res.ok) {
      const data = await res.json();
      const parts = data.candidates?.[0]?.content?.parts || [];
      for (const part of parts) {
        if (part.functionCall) {
          toolCalls.push({
            id: `call_${toolCalls.length}_${Date.now()}`,
            name: part.functionCall.name,
            input: part.functionCall.args || {}
          });
        }
      }
    }

    return {
      content: result.content,
      toolCalls,
      model: result.model,
      usage: result.usage,
      provider: PROVIDER
    };
  }
}
