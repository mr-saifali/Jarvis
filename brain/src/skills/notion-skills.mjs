/**
 * Notion skills — Marcus keeps notes and tasks in the same workspace you use.
 *
 * Needs NOTION_TOKEN (an internal integration token) and, optionally:
 *   NOTION_INBOX_PAGE_ID  page or database where quick notes are appended
 *   NOTION_TASK_DB_ID     database where "notion task <text>" creates a row
 * The page/database must be shared with the integration, otherwise Notion
 * answers 404 — that is a permission, not a bug, and it is reported as such.
 *
 * No delete tool exists: Marcus can add and read, never destroy.
 */
const API = "https://api.notion.com/v1";
const VERSION = "2022-06-28";
const CONFIRM_TTL_MS = 120_000;

const pending = new Map();
const short = (value, max = 400) => String(value ?? "").replace(/\s+/g, " ").trim().slice(0, max);

export function notionConfig(env = process.env) {
  return {
    token: String(env.NOTION_TOKEN || "").trim(),
    inbox: String(env.NOTION_INBOX_PAGE_ID || "").trim(),
    tasks: String(env.NOTION_TASK_DB_ID || "").trim()
  };
}

export function isNotionCommand(text) {
  return /\bnotion\b/i.test(String(text || ""));
}

export function clearPendingNotion() {
  pending.clear();
}

async function notion(config, path, { method = "GET", body = null, fetchImpl = fetch } = {}) {
  const response = await fetchImpl(`${API}${path}`, {
    method,
    headers: {
      Authorization: `Bearer ${config.token}`,
      "Notion-Version": VERSION,
      "Content-Type": "application/json"
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  });
  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = null;
  }
  if (!response.ok) {
    if (response.status === 404) {
      throw new Error("Notion page/database integration ke saath share nahi hai (404). Notion me page kholke ⋯ → Connections → integration add karein.");
    }
    throw new Error(
      response.status === 401
        ? "NOTION_TOKEN galat hai (401)."
        : data?.message || `Notion ${method} ${path} failed (${response.status})`
    );
  }
  return data;
}

function richText(text) {
  return [{ type: "text", text: { content: String(text).slice(0, 1900) } }];
}

function plainText(blocks) {
  const lines = [];
  for (const block of blocks || []) {
    const value =
      block?.paragraph?.rich_text ||
      block?.heading_1?.rich_text ||
      block?.heading_2?.rich_text ||
      block?.heading_3?.rich_text ||
      block?.bulleted_list_item?.rich_text ||
      block?.numbered_list_item?.rich_text ||
      block?.to_do?.rich_text ||
      block?.quote?.rich_text ||
      [];
    const text = value.map((item) => item.plain_text || "").join("").trim();
    if (text) lines.push(text);
    if (lines.length >= 25) break;
  }
  return lines.join("\n");
}

function normalizeId(input) {
  const raw = String(input || "").trim();
  const uuid = raw.match(/[0-9a-f]{32}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i);
  return uuid ? uuid[0] : raw;
}

async function searchPages(config, query, fetchImpl) {
  const data = await notion(config, "/search", {
    method: "POST",
    body: { query: query || "", page_size: 8, sort: { direction: "descending", timestamp: "last_edited_time" } },
    fetchImpl
  });
  const results = data?.results || [];
  if (!results.length) return "Notion me kuch nahi mila.";
  return results
    .map((item) => {
      const title =
        item.title?.map?.((t) => t.plain_text).join("") ||
        item.properties?.["Name"]?.title?.map?.((t) => t.plain_text).join("") ||
        item.properties?.title?.title?.map?.((t) => t.plain_text).join("") ||
        item.id;
      return `• ${short(title, 60)} (${item.object} ${item.id})`;
    })
    .join("\n");
}

async function readPage(config, pageId, fetchImpl) {
  const id = normalizeId(pageId);
  const blocks = await notion(config, `/blocks/${id}/children?page_size=40`, { fetchImpl });
  const text = plainText(blocks?.results);
  return text ? `${id}\n${text}` : `${id} me text nahi mila.`;
}

async function appendNote(config, text, fetchImpl, parentId = null) {
  const target = parentId || config.inbox;
  if (!target) {
    throw new Error("Pehle NOTION_INBOX_PAGE_ID set karein (jis page me notes jayenge).");
  }
  await notion(config, `/blocks/${normalizeId(target)}/children`, {
    method: "PATCH",
    body: {
      children: [
        {
          object: "block",
          type: "bulleted_list_item",
          bulleted_list_item: { rich_text: richText(`${text} · ${new Date().toISOString().slice(0, 16).replace("T", " ")}`) }
        }
      ]
    },
    fetchImpl
  });
  return `Notion me note add ho gaya.`;
}

async function addTask(config, title, fetchImpl) {
  if (!config.tasks) throw new Error("NOTION_TASK_DB_ID set nahi hai (tasks database).");
  const database = await notion(config, `/databases/${normalizeId(config.tasks)}`, { fetchImpl });
  const titleKey =
    Object.entries(database?.properties || {}).find(([, value]) => value.type === "title")?.[0] || "Name";
  await notion(config, "/pages", {
    method: "POST",
    body: {
      parent: { database_id: normalizeId(config.tasks) },
      properties: { [titleKey]: { title: richText(title) } }
    },
    fetchImpl
  });
  return `Task add ho gaya: ${short(title, 60)}`;
}

function confirm(text, run) {
  pending.set("default", { run, at: Date.now() });
  return `${text}\nPakka? "haan" likhiye (2 minute me).`;
}

export async function runNotionSkill(text, { env = process.env, fetchImpl = fetch, now = Date.now() } = {}) {
  const message = String(text || "").trim();
  if (!message) return null;
  const lower = message.toLowerCase();
  const answer = (summary, ok = true) => ({ kind: "skill", skill: "notion", summary, status: ok ? "answered" : "failed", ok });

  if (/^(?:haan|han|haa|yes|yep|ok|okay|karo|kar do|confirm)\b/.test(lower)) {
    const entry = pending.get("default");
    if (!entry || now - entry.at > CONFIRM_TTL_MS) return null;
    pending.delete("default");
    try {
      return answer(await entry.run());
    } catch (error) {
      return answer(short(error?.message || error), false);
    }
  }
  if (/^(?:nahi|no|cancel|rehne do|chhodo)\b/.test(lower) && pending.has("default")) {
    pending.clear();
    return answer("Theek hai, cancel kar diya.");
  }
  if (!isNotionCommand(message)) return null;

  const config = notionConfig(env);
  if (!config.token) return answer("Notion ke liye NOTION_TOKEN chahiye (Vercel env me).", false);

  try {
    const taskMatch = message.match(/\bnotion\s+task\s*[:,-]?\s*(.{2,300})$/i);
    if (taskMatch) {
      const title = taskMatch[1].trim();
      return answer(confirm(`Task banaunga: "${short(title, 70)}".`, () => addTask(config, title, fetchImpl)));
    }
    const noteMatch = message.match(/\bnotion\s+(?:me\s+)?(?:note|likho|save)\s*[:,-]?\s*(.{2,1900})$/i);
    if (noteMatch) {
      const note = noteMatch[1].trim();
      return answer(confirm(`Notion me note add karunga: "${short(note, 70)}".`, () => appendNote(config, note, fetchImpl)));
    }
    const readMatch = message.match(/\bnotion\s+(?:padho|read|kholo)\s+(.{3,120})$/i);
    if (readMatch) {
      return answer(await readPage(config, readMatch[1], fetchImpl));
    }
    const searchMatch = message.match(/\bnotion\s+(?:me\s+)?(?:search|dhoondo?|dhundo)\s+(.{2,120})$/i);
    if (searchMatch) {
      return answer(await searchPages(config, searchMatch[1].trim(), fetchImpl));
    }
    return answer(await searchPages(config, "", fetchImpl));
  } catch (error) {
    return answer(short(error?.message || error), false);
  }
}
