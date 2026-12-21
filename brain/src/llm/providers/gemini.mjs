// MARCUS — Google Gemini Provider (legacy router adapter)
import { guardedFetch } from '../spending-guard.mjs';
import { modelHttpError } from '../provider-errors.mjs';
import {
  geminiContents,
  geminiGenerationConfig,
  geminiSystemInstruction,
  geminiTools,
  geminiUsage,
  parseGeminiResponse
} from './gemini-compat.mjs';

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

  _requestBody(messages, options = {}) {
    const {
      temperature = 0.7,
      maxTokens = 4096,
      tools = null,
      responseSchema = null,
      thinkingLevel = null
    } = options;
    const body = {
      contents: geminiContents(messages, { model: this.model }),
      generationConfig: geminiGenerationConfig({
        model: this.model,
        temperature,
        maxTokens,
        thinkingLevel,
        responseFormat: responseSchema ? { jsonSchema: responseSchema } : null
      })
    };
    const systemInstruction = geminiSystemInstruction(messages);
    if (systemInstruction) body.systemInstruction = systemInstruction;
    const geminiToolsValue = geminiTools(tools);
    if (geminiToolsValue) body.tools = geminiToolsValue;
    return body;
  }

  /** Unified chat interface — Gemini generateContent format. */
  async chat(messages, options = {}) {
    const body = this._requestBody(messages, options);
    const url = `${this.baseUrl}/${encodeURIComponent(this.model)}:generateContent`;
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
      throw modelHttpError({ label: 'Gemini', status: res.status, bodyText: errText, headers: res.headers });
    }

    const data = await res.json();
    return {
      ...parseGeminiResponse(data, { model: this.model }),
      model: this.model,
      usage: geminiUsage(data.usageMetadata),
      provider: PROVIDER
    };
  }

  /** Streaming text chat. Tool calling uses the non-streaming path above so
   * original function-call parts and thought signatures remain intact. */
  async *chatStream(messages, options = {}) {
    const body = this._requestBody(messages, { ...options, tools: null, responseSchema: null });
    const url = `${this.baseUrl}/${encodeURIComponent(this.model)}:streamGenerateContent?alt=sse`;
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
      throw modelHttpError({ label: 'Gemini', status: res.status, bodyText: errText, headers: res.headers });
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
          if (payload === '[DONE]') return;
          try {
            const event = JSON.parse(payload);
            const parts = event.candidates?.[0]?.content?.parts || [];
            for (const part of parts) {
              if (typeof part.text === 'string' && part.text && part.thought !== true) yield part.text;
            }
          } catch { /* skip keep-alives and partial events */ }
        }
      }
    } finally {
      reader.releaseLock();
    }
  }

  /** One authorized request returns text and/or tool calls. The previous
   * implementation fetched twice and discarded functionCall parts. */
  async toolUse(messages, tools, options = {}) {
    return this.chat(messages, { ...options, tools });
  }
}
