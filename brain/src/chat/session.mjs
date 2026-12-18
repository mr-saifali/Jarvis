/**
 * JARVIS X — Chat: multi-turn conversation + memory context.
 * Model na ho to bhi graceful fallback (deterministic commands ka hint).
 */
import { makeId } from "../store.mjs";
import { buildContext } from "../memory/index.mjs";
import { llmComplete, llmConfig, ModelUnavailable } from "../llm/index.mjs";

const PERSONA = `You are J.A.R.V.I.S., a personal agent on the user's Android phone.
- Be concise, warm and capable. Match the user's language (Hindi/Hinglish/English).
- You can remember facts, plan phone actions and execute via tools.
- Never invent facts. If you need a detail, ask.
- Do not claim an action succeeded unless the system told you so.`;

async function append(store, session, userText, reply) {
  const history = Array.isArray(session.messages) ? session.messages : [];
  await store.updateSession(session.id, {
    messages: [
      ...history,
      { role: "user", content: userText },
      { role: "assistant", content: reply }
    ].slice(-40)
  });
}

export async function chat(store, { sessionId = null, message, device = null }) {
  const text = String(message || "").trim();
  if (!text) throw Object.assign(new Error("Message is required."), { status: 400 });

  let session = sessionId ? await store.getSession(sessionId) : null;
  if (!session) {
    session = await store.createSession({
      id: makeId("chat"),
      device_id: device?.id || null,
      title: text.slice(0, 80),
      messages: []
    });
  }

  const memoryCtx = await buildContext(store, text);
  const history = Array.isArray(session.messages) ? session.messages : [];
  const messages = [
    { role: "system", content: PERSONA },
    ...(memoryCtx ? [{ role: "system", content: memoryCtx }] : []),
    ...history.slice(-12).map((m) => ({ role: m.role, content: m.content })),
    { role: "user", content: text }
  ];

  if (!llmConfig().enabled) {
    const reply =
      "Abhi koi model configured nahi hai — memory aur deterministic commands (DND, brightness, reminders, routines) chalte hain. API key daalte hi main poora agent ban jaunga.";
    await append(store, session, text, reply);
    return { reply, sessionId: session.id, modelUsed: false };
  }

  try {
    const out = await llmComplete({
      task: "chat",
      route: "chat",
      store,
      sessionId: session.id,
      messages,
      maxTokens: 600,
      temperature: 0.5
    });
    await append(store, session, text, out.content);
    return { reply: out.content, sessionId: session.id, modelUsed: true };
  } catch (err) {
    if (!(err instanceof ModelUnavailable)) throw err;
    const reply = "Model abhi unreachable hai. Deterministic commands abhi bhi chalte hain.";
    await append(store, session, text, reply);
    return { reply, sessionId: session.id, modelUsed: false };
  }
}
