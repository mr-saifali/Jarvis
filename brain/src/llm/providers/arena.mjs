// MARCUS — Arena API provider (https://platform.arena.ai/docs/api)
// One key for many labs through an OpenAI-compatible gateway. Requests still
// go through the spending guard like every other remote provider.
import { guardedFetch } from '../spending-guard.mjs';
import { OpenRouterProvider } from './openrouter.mjs';

const PROVIDER = 'arena';
export const ARENA_DEFAULT_URL = 'https://api.arena.ai/v1/chat/completions';

export class ArenaProvider extends OpenRouterProvider {
  constructor({ baseUrl = ARENA_DEFAULT_URL, ...rest }) {
    if (!rest.apiKey) throw new Error('Arena API key required');
    super({ ...rest, baseUrl });
    this.provider = PROVIDER;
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
}
