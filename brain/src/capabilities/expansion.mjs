/**
 * Honest expansion catalog. This is deliberately separate from the older
 * device ability catalog: a provider variable is not an implementation or a
 * live verification receipt.
 *
 * Env names below are configuration contracts, not secret values. Names marked
 * "proposed" in the expansion plan are reserved for their future adapter and
 * do not imply that the adapter already exists.
 */

export const EXPANSION_STATUSES = Object.freeze({
  LIMITED: "limited",
  SETUP_REQUIRED: "setup_required",
  CONFIGURED_UNVERIFIED: "configured_unverified",
  READY_VERIFIED: "ready_verified"
});

const definitions = [
  {
    id: "web_page_fetch",
    name: "Bounded public page fetch",
    category: "Arena core",
    implemented: true,
    baseline: "limited",
    requiredEnv: [],
    requirements: ["DNS/private-address/redirect checks", "response bounds"],
    note: "Shared secure fetcher; live internet and provider behavior still require verification."
  },
  {
    id: "web_search_instant_answer",
    name: "DuckDuckGo Instant Answer",
    category: "Arena core",
    implemented: true,
    baseline: "limited",
    requiredEnv: [],
    requirements: ["network access"],
    note: "Existing basic search only; this is not full web search."
  },
  {
    id: "web_search_full",
    name: "Full web search with citations",
    category: "Arena core",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["GOOGLE_SEARCH_API_KEY", "GOOGLE_SEARCH_ENGINE_ID"],
    requirements: ["Google Custom Search API or another explicitly selected provider", "result adapter", "live citation test"],
    note: "Google was selected as a possible provider; no search adapter or live key is present yet."
  },
  {
    id: "image_search",
    name: "Image search",
    category: "Arena core",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["GOOGLE_SEARCH_API_KEY", "GOOGLE_SEARCH_ENGINE_ID"],
    requirements: ["image-search-enabled provider", "result/license metadata", "bounded thumbnails"],
    note: "Not implemented; a text search key alone is not proof of image search access."
  },
  {
    id: "image_generation",
    name: "Image generation and editing",
    category: "Arena core",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["GEMINI_API_KEY", "GEMINI_IMAGE_MODEL"],
    requirements: ["Google image-model access", "content policy", "private artifact storage", "live generation/edit test"],
    note: "GEMINI_IMAGE_MODEL is a proposed contract; no image provider adapter exists yet."
  },
  {
    id: "artifacts_private_storage",
    name: "Permanent private artifacts",
    category: "Files",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["SUPABASE_URL", "SUPABASE_SERVICE_ROLE_KEY", "JARVIS_ARTIFACT_BUCKET"],
    requirements: ["private bucket", "owner-prefixed objects", "authorized download", "retention/deletion test"],
    note: "Phase 2 of the selected file-retention plan; session VM files are separate."
  },
  {
    id: "voice_native",
    name: "Native Android recognizer and TTS",
    category: "Voice",
    implemented: true,
    baseline: "limited",
    requiredEnv: [],
    requirements: ["Android build", "physical-device microphone/TTS test"],
    note: "Existing one-shot/native path; not streaming or barge-in and not device-verified here."
  },
  {
    id: "voice_streaming",
    name: "Streaming STT/TTS with barge-in",
    category: "Muse plan",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["GOOGLE_SPEECH_CREDENTIALS"],
    requirements: ["selected streaming speech provider", "Android audio pipeline", "latency/interruption tests"],
    note: "GOOGLE_SPEECH_CREDENTIALS is proposed; Gemini text access does not enable streaming speech."
  },
  {
    id: "code_intelligence",
    name: "Bounded literal code search and heuristic static outlines",
    category: "Code intelligence",
    implemented: true,
    baseline: "limited",
    requiredEnv: ["JARVIS_CODE_INTELLIGENCE", "JARVIS_CODE_ROOT", "JARVIS_CODE_OWNERS"],
    requiredValues: { JARVIS_CODE_INTELLIGENCE: "true" },
    requirements: ["absolute server-controlled repository root", "explicit owner allowlist", "READ_CODE confirmation", "ripgrep binary", "path/symlink/secret exclusions and output/time bounds"],
    note: "Real ripgrep literal search plus regex-based outlines/static import specifiers have local integration tests. This is not Tree-sitter, LSP, Semgrep, semantic references, diagnostics, or a live quality benchmark."
  },
  {
    id: "terminal_one_shot",
    name: "One-shot ephemeral Docker/Daytona terminal",
    category: "Terminal",
    implemented: true,
    baseline: "limited",
    requiredEnv: ["JARVIS_SANDBOX_PROVIDER"],
    requirements: ["explicit provider setup and Docker worker authorization where applicable", "live execution, isolation, output-stream and cleanup receipt"],
    note: "Modular Docker/Daytona adapter contracts and mocked tests exist; no real daemon/provider run has verified this capability."
  },
  {
    id: "terminal_persistent_pty",
    name: "Persistent interactive PTY and continuous stdin",
    category: "Terminal",
    implemented: true,
    baseline: "limited",
    requiredEnv: ["JARVIS_TERMINAL_WORKER_URL", "JARVIS_TERMINAL_WORKER_TOKEN"],
    requirements: ["always-on Node 22.19+ single-replica worker", "explicit Docker socket authorization or separately approved legacy Daytona setup", "owner-scoped durable store", "approval/quotas", "real reconnect/input/output/cleanup verification"],
    note: "Service, worker, Docker/Daytona adapters and mocked recovery tests exist; no always-on deployment, durable Supabase terminal store, or real PTY reconnect is verified."
  },
  {
    id: "terminal_session_files",
    name: "Session-lifetime guest files",
    category: "Terminal",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["JARVIS_TERMINAL_WORKER_URL", "JARVIS_TERMINAL_WORKER_TOKEN"],
    requirements: ["named session retention", "real reconnect test", "expiry/explicit-kill deletion receipt"],
    note: "Session-lifetime guest files are represented by the persistent adapter contract; real persistence and deletion remain unverified. Files do not survive sandbox destruction."
  },
  {
    id: "oauth_connectors",
    name: "Gmail/Calendar/Drive/Spotify/Notion/WhatsApp connectors",
    category: "Muse plan",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["GOOGLE_OAUTH_CLIENT_ID", "GOOGLE_OAUTH_CLIENT_SECRET", "GOOGLE_OAUTH_REDIRECT_URI"],
    requirements: ["per-provider developer apps", "exact OAuth scopes", "encrypted token store", "consent/revocation tests"],
    note: "Only manifests/placeholders exist. Arena authorizations cannot be reused; each provider needs its own consent."
  },
  {
    id: "mcp_connectors",
    name: "Allowlisted MCP connectors",
    category: "Muse plan",
    implemented: false,
    baseline: "setup",
    requiredEnv: ["JARVIS_MCP_ALLOWLIST"],
    requirements: ["explicit server allowlist", "tool schemas/risk review", "authentication and egress policy"],
    note: "No arbitrary model-selected MCP server or unreviewed tool execution."
  },
  {
    id: "perception_and_proactive",
    name: "Screen perception and proactive goals",
    category: "Muse plan",
    implemented: true,
    baseline: "limited",
    requiredEnv: ["GEMINI_API_KEY"],
    requirements: ["Android capture hook", "vision/model live test", "physical-device proactive test"],
    note: "Base modules exist; live model, capture, and device behavior are not verified by this catalog."
  }
];

function present(env, name) {
  return Boolean(String(env?.[name] || "").trim());
}

function cleanProof(value) {
  return String(value || "").replace(/[\r\n]+/g, " ").slice(0, 500);
}

/**
 * `verification` is trusted server-side evidence, never a request parameter.
 * Each entry may be { verified: true, proof: "receipt/reference" }. Env
 * configuration alone can never produce READY_VERIFIED.
 */
export function getExpansionCapabilities({ env = process.env, verification = {} } = {}) {
  return definitions.map((definition) => {
    const configured = (name) => present(env, name) && (
      definition.requiredValues?.[name] === undefined || String(env?.[name] ?? "") === definition.requiredValues[name]
    );
    const presentEnv = definition.requiredEnv.filter(configured);
    const missingEnv = definition.requiredEnv.filter((name) => !configured(name));
    const configurationPresent = definition.requiredEnv.length > 0 && missingEnv.length === 0;
    const evidence = verification?.[definition.id];
    const proof = cleanProof(evidence?.proof);
    const verified = definition.implemented && evidence?.verified === true && Boolean(proof);
    let status = EXPANSION_STATUSES.SETUP_REQUIRED;
    if (verified) status = EXPANSION_STATUSES.READY_VERIFIED;
    else if (definition.implemented && definition.requiredEnv.length > 0 && !configurationPresent) status = EXPANSION_STATUSES.SETUP_REQUIRED;
    else if (definition.implemented && definition.baseline === "limited") status = EXPANSION_STATUSES.LIMITED;
    else if (definition.implemented && configurationPresent) status = EXPANSION_STATUSES.CONFIGURED_UNVERIFIED;

    return {
      id: definition.id,
      name: definition.name,
      category: definition.category,
      status,
      implemented: definition.implemented,
      configurationRequired: definition.requiredEnv.length > 0,
      configurationPresent: definition.requiredEnv.length > 0 ? configurationPresent : null,
      configuredEnvNames: presentEnv,
      missingEnvNames: missingEnv,
      verified,
      proof: verified ? proof : "",
      requirements: [...definition.requirements],
      note: definition.note
    };
  });
}

export function expansionCapabilitySummary(capabilities = getExpansionCapabilities()) {
  const statuses = {};
  for (const capability of capabilities) statuses[capability.status] = (statuses[capability.status] || 0) + 1;
  return {
    total: capabilities.length,
    statuses,
    verified: capabilities.filter((capability) => capability.verified).length,
    implemented: capabilities.filter((capability) => capability.implemented).length
  };
}

export function validateExpansionCatalog(capabilities = getExpansionCapabilities({ env: {} })) {
  const errors = [];
  const ids = new Set();
  for (const capability of capabilities) {
    if (!capability.id || ids.has(capability.id)) errors.push(`Duplicate or missing capability id: ${capability.id}`);
    ids.add(capability.id);
    if (!Object.values(EXPANSION_STATUSES).includes(capability.status)) errors.push(`Invalid status for ${capability.id}`);
    if (capability.verified && (!capability.implemented || capability.status !== EXPANSION_STATUSES.READY_VERIFIED || !capability.proof)) {
      errors.push(`Verified capability lacks implementation/proof: ${capability.id}`);
    }
    if (JSON.stringify(capability).match(/(?:api[_-]?key|secret|token)\"?\s*:\s*\"[^\"]+/i)) {
      errors.push(`Possible secret value exposed for ${capability.id}`);
    }
  }
  return errors;
}

export const EXPANSION_CAPABILITY_IDS = Object.freeze(definitions.map(({ id }) => id));
