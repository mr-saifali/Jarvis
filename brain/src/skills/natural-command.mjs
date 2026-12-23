import { getWeather, getNews, translate, convertUnit, defineWord, convertCurrency, getStockPrice, getWikipediaSummary, readRssFeed, getYoutubeTranscript } from "./utility-skills.mjs";
import { webSearch, readWebPage } from "./web-skills.mjs";
import { analyzeSentiment } from "./ai-skills.mjs";
import { analyzeText } from "./web-skills.mjs";
import { createEmailDraft, planStudy, planWorkout, findRecipe } from "./productivity-skills.mjs";
import { remember, recall } from "../memory/index.mjs";
import { runGithubSkill } from "./github-skills.mjs";
import { runOpsSkill } from "./ops-skills.mjs";
import { runRunnerSkill } from "./runner-skills.mjs";
import { runNotionSkill } from "./notion-skills.mjs";

const clip = (value, max = 1800) => String(value ?? "").replace(/\s+/g, " ").trim().slice(0, max);
const clean = (value, max = 500) => String(value ?? "").replace(/[\u0000-\u001f\u007f]/g, " ").trim().slice(0, max);
const unquote = (value) => clean(value).replace(/^["']|["']$/g, "").trim();
const result = (skill, summary, data = null) => ({
  kind: "skill",
  skill,
  summary: clip(summary),
  result: data,
  ok: !data?.error,
  status: data?.error ? "failed" : "answered"
});
const failed = (resultData) => resultData?.error ? String(resultData.error) : "";

const UNIT_ALIASES = new Map(Object.entries({
  km: "km", kilometer: "km", kilometers: "km", kilometre: "km", kilometres: "km",
  mi: "mi", mile: "mi", miles: "mi",
  m: "m", meter: "m", meters: "m", metre: "m", metres: "m",
  ft: "ft", foot: "ft", feet: "ft",
  cm: "cm", centimeter: "cm", centimeters: "cm",
  in: "in", inch: "in", inches: "in",
  kg: "kg", kilogram: "kg", kilograms: "kg",
  lb: "lb", lbs: "lb", pound: "lb", pounds: "lb",
  g: "g", gram: "g", grams: "g",
  oz: "oz", ounce: "oz", ounces: "oz",
  c: "c", celsius: "c", f: "f", fahrenheit: "f", k: "k", kelvin: "k",
  kmh: "kmh", "km/h": "kmh", mph: "mph",
  gb: "gb", mb: "mb", tb: "tb",
  h: "h", hr: "h", hrs: "h", hour: "h", hours: "h",
  min: "min", mins: "min", minute: "min", minutes: "min",
  day: "days", days: "days"
}));

const CURRENCIES = new Set(["USD", "INR", "EUR", "GBP", "JPY", "AUD", "CAD", "SGD", "AED"]);
const LANGUAGES = new Map(Object.entries({
  hindi: "hi", english: "en", bengali: "bn", telugu: "te", tamil: "ta", marathi: "mr",
  gujarati: "gu", kannada: "kn", malayalam: "ml", punjabi: "pa", urdu: "ur",
  spanish: "es", french: "fr", german: "de", japanese: "ja", korean: "ko", chinese: "zh",
  arabic: "ar", portuguese: "pt", russian: "ru", italian: "it", turkish: "tr"
}));

async function memoryCommand(store, text, { deviceId }) {
  let match = text.match(/^(?:remember|yaad rakho)\s*[:,-]?\s+(.+)$/iu);
  if (match) {
    const content = clean(match[1], 1000);
    if (!content) return result("memory", "What would you like me to remember?");
    const saved = await remember(store, {
      text: content,
      source: "user",
      deviceId,
      explicit: true,
      allowModel: false
    });
    const count = saved.remembered?.length || 0;
    return result("memory", count
      ? `Remembered ${count} fact${count === 1 ? "" : "s"}: ${saved.remembered.map((item) => item.text).join("; ")}`
      : "I could not extract a clear fact from that. Try: Remember that my meeting is Friday at 3 PM.", saved);
  }

  match = text.match(/^(?:what do you remember(?: about)?|recall|yaad hai kya(?: about)?)\s*[:,-]?\s*(.+)?$/iu);
  if (match) {
    const query = clean(match[1] || "", 200);
    const memories = await recall(store, query, { limit: 5, deviceId });
    return result("memory", memories.length
      ? `I found ${memories.length} matching memor${memories.length === 1 ? "y" : "ies"}: ${memories.map((item) => item.text).join(" · ")}`
      : query ? `I found no memory matching “${query}”.` : "Your memory vault is empty.", memories);
  }

  if (/^(?:forget|delete)\b/i.test(text) && /memor/i.test(text)) {
    return result("memory", "For safety, I did not delete anything from a vague voice command. Open Settings → Memory and use the explicit Delete control, or call DELETE /api/memory with an exact id.");
  }
  return null;
}

function conversionCommand(text) {
  const match = text.match(/^convert\s+(-?\d+(?:\.\d+)?)\s+([a-zA-Z/]+)\s+(?:to|into|in)\s+([a-zA-Z/]+)$/i);
  if (!match) return null;
  const value = Number(match[1]);
  const rawFrom = match[2];
  const rawTo = match[3];
  const fromCurrency = rawFrom.toUpperCase();
  const toCurrency = rawTo.toUpperCase();
  if (CURRENCIES.has(fromCurrency) && CURRENCIES.has(toCurrency)) {
    return { currency: true, value, from: fromCurrency, to: toCurrency };
  }
  const from = UNIT_ALIASES.get(rawFrom.toLowerCase());
  const to = UNIT_ALIASES.get(rawTo.toLowerCase());
  if (!from || !to) return { error: `I do not support converting ${rawFrom} to ${rawTo}. Try km to miles, C to F, or USD to INR.` };
  return { currency: false, value, from, to };
}

function studyCommand(text) {
  let match = text.match(/^(?:create |make |give me )?(?:a )?study plan(?: for)?\s+([a-z0-9 &+-]+?)\s+(?:for\s+)?(\d+(?:\.\d+)?)\s*hours?$/i);
  if (match) return { subject: match[1].trim(), hours: Number(match[2]) };
  match = text.match(/^(?:create |make |give me )?(?:a )?(\d+(?:\.\d+)?)\s*hour\s+([a-z0-9 &+-]+?)\s+study plan$/i);
  if (match) return { subject: match[2].trim(), hours: Number(match[1]) };
  return null;
}

export async function executeNaturalSkill(store, input, { deviceId = null } = {}) {
  const text = clean(input, 4000).replace(/\s+/g, " ").trim();
  if (!text) return null;

  // GitHub first: repo/PR/CI/APK questions and approval-gated writes.
  const github = await runGithubSkill(text);
  if (github) return github;

  // Vercel deploys and Supabase health/history.
  const ops = await runOpsSkill(text);
  if (ops) return ops;

  // Free sandbox/test runner (GitHub Actions) and free image generation.
  const runner = await runRunnerSkill(text);
  if (runner) return runner;

  // Notes and tasks in Notion.
  const notionSkill = await runNotionSkill(text);
  if (notionSkill) return notionSkill;

  const remembered = await memoryCommand(store, text, { deviceId });
  if (remembered) return remembered;

  let match = text.match(/^(?:calculate|compute|solve)\s+(.+?)\??$/i);
  if (match) {
    const expression = match[1].trim();
    if (!/^[0-9+\-*/().^%\s]+$/.test(expression) || !/\d/.test(expression)) {
      return result("math", "Use a numeric expression such as: Calculate (12 + 8) * 3.");
    }
    const { solveMath } = await import("./utility-skills.mjs");
    const data = solveMath({ expression });
    return result("math", failed(data) || `${expression} = ${data.result}.`, data);
  }

  if (/^convert\b/i.test(text)) {
    const conversion = conversionCommand(text);
    if (!conversion) return result("convert", "Try: Convert 10 km to miles, Convert 30 C to F, or Convert 100 USD to INR.");
    if (conversion.error) return result("convert", conversion.error);
    const data = conversion.currency
      ? await convertCurrency(conversion)
      : convertUnit(conversion);
    return result("convert", failed(data) || (conversion.currency
      ? `${conversion.value} ${conversion.from} = ${data.result} ${conversion.to} at rate ${data.rate}. Provider timestamp: ${data.timestamp || "not reported"}.`
      : data.output ? `${data.input} = ${data.output}.` : "Conversion completed."), data);
  }

  if (/\b(?:weather|mausam)\b/i.test(text)) {
    match = text.match(/\bweather\s+(?:in|for|at)\s+([a-zA-Z][a-zA-Z .'-]{1,70})/i) || text.match(/^weather\s+([a-zA-Z][a-zA-Z .'-]{1,70})$/i);
    const city = clean(match?.[1], 80).replace(/\s+(?:today|now|please)$/i, "").trim();
    if (!city) return result("weather", "Which city should I check? Try: Weather in Mumbai.");
    const data = await getWeather({ city });
    return result("weather", failed(data) || `${data.city}: ${data.condition}, ${data.temperature}. Feels like ${data.feels_like}; humidity ${data.humidity}; wind ${data.wind}. Today ${data.today_low}–${data.today_high}; precipitation chance ${data.precipitation}.`, data);
  }

  match = text.match(/^(?:give me |show me |get )?(?:the )?(?:latest )?(?:(technology|tech|sports|business|entertainment|health|science)\s+)?news(?: headlines)?$/i);
  if (match) {
    const category = match[1]?.toLowerCase() === "tech" ? "technology" : match[1]?.toLowerCase() || "general";
    const data = await getNews({ category, count: 5 });
    const headlines = (data.articles || []).slice(0, 5).map((article, index) => `${index + 1}. ${article.title}${article.source ? ` — ${article.source}` : ""}${article.link ? ` (${article.link})` : ""}`).join("\n");
    return result("news", failed(data) || (headlines ? `Top ${category} headlines:\n${headlines}` : `No ${category} headlines were returned by the provider.`), data);
  }

  match = text.match(/^(?:search|web search)(?: the web)?(?: for)?\s+(.+)$/i);
  if (match) {
    const query = clean(match[1], 300);
    const data = await webSearch({ query, count: 5 });
    const answers = (data.results || []).slice(0, 3).map((item) => `${item.title ? `${item.title}: ` : ""}${item.text || ""}${item.url ? ` (${item.url})` : ""}`).join("\n");
    return result("web_search", failed(data) || (answers || `No instant answer was returned for “${query}”. Try a more specific query or use the browser tools.`), data);
  }

  match = text.match(/^(?:what is |what's |check |get )?(?:the )?(?:price of |stock price of |share price of |quote for )?([A-Za-z0-9 .\-^=&]{1,30}?)(?:\s+(?:stock|share) price|\s+price)?\??$/i)
    || text.match(/^([A-Za-z0-9 .\-^=&]{1,30}?)\s+(?:stock|share) price\??$/i);
  // light intent gate so plain questions don't become ticker guesses:
  const stockIntent = /\b(stock|share) (price|quote)\b/i.test(text)
    || /^(?:price of|quote for|what is (?:the )?(?:price|quote) of)\b/i.test(text);
  if (match && stockIntent) {
    const symbol = clean(match[1].replace(/^stock (?:price|quote) of /i, "").replace(/^share (?:price|quote) of /i, "").replace(/^(?:the\s+)?price of\s+/i, ""), 40).trim();
    if (symbol) {
      const data = await getStockPrice({ symbol });
      return result("stock_price", failed(data) || `${data.name || data.symbol} (${data.symbol}${data.exchange ? `, ${data.exchange}` : ""}): ${data.price}${data.changePercent !== null && data.changePercent !== undefined ? ` (${data.changePercent > 0 ? "+" : ""}${data.changePercent}% today)` : ""}${data.marketState ? `, market ${data.marketState}` : ""}.`, data);
    }
  }

  // Explicit signals only ("who is", "tell me about", "wikipedia...") or a
  // capitalised topic after "what is" — generic questions still reach the LLM.
  match = text.match(/^(?:who is|tell(?: me)? about|wikipedia(?: for)?)\s+([^?.!]{2,120})\??$/i)
    || text.match(/^what(?:'s| is)\s+([A-Z][^?.!]{1,119})\??$/);
  if (match) {
    const topic = clean(match[1], 200).replace(/\s+(?:according to wikipedia|please)$/i, "").trim();
    if (topic) {
      const data = await getWikipediaSummary({ query: topic });
      return result("wikipedia", failed(data) || `${data.title}: ${clip(data.extract, 1200)} (${data.url})`, data);
    }
  }

  match = text.match(/^(?:read|open and read|summarize|summerize)\s+(https?:\/\/\S+)$/i);
  if (match) {
    const url = match[1];
    const data = await readWebPage({ url, maxLength: 4000 });
    return result("read_page", failed(data) || `${data.title || url}: ${clip(data.content, 1500)}`, data);
  }

  match = text.match(/^(?:read|check|get|show).{0,20}?\b(?:rss|feed)\b(?: from)?\s+(https?:\/\/\S+)$/i);
  if (match) {
    const data = await readRssFeed({ url: match[1], count: 5 });
    const headlines = (data.items || []).map((item, index) => `${index + 1}. ${item.title}${item.link ? ` (${item.link})` : ""}`).join("\n");
    return result("rss", failed(data) || (headlines || "This feed returned no readable items."), data);
  }

  if (/transcript|subtitle|caption/i.test(text) && /youtube|youtu\.be/i.test(text)) {
    const urlMatch = text.match(/https?:\/\/\S+/);
    const data = await getYoutubeTranscript({ url: urlMatch ? urlMatch[0] : text });
    return result("youtube_transcript", failed(data) || `Transcript (${data.charCount} characters): ${clip(data.transcript, 1500)}`, data);
  }

  match = text.match(/^define\s+([a-zA-Z][a-zA-Z-]{0,79})$/i);
  if (match) {
    const data = await defineWord({ word: match[1] });
    const definitions = (data.meanings || []).slice(0, 2).flatMap((meaning) => (meaning.definitions || []).slice(0, 1).map((entry) => `${meaning.partOfSpeech}: ${entry.definition}`));
    return result("dictionary", failed(data) || `${data.word}${data.phonetic ? ` (${data.phonetic})` : ""}: ${definitions.join(" ") || "No definition returned."}`, data);
  }

  match = text.match(/^translate\s+(.+?)\s+(?:to|into)\s+([a-zA-Z]+)$/i);
  if (match) {
    const content = unquote(match[1]);
    const to = LANGUAGES.get(match[2].toLowerCase());
    if (!content || !to) return result("translate", "Try: Translate Good morning to Hindi. Supported language names are listed in the utility skills API.");
    const data = await translate({ text: content.slice(0, 1000), from: "auto", to });
    return result("translate", failed(data) || `${data.translated}`, data);
  }

  if (/^(?:tell me )?(?:a )?(?:random )?joke$/i.test(text)) {
    const { getJoke } = await import("./utility-skills.mjs");
    const data = await getJoke();
    return result("joke", failed(data) || `${data.setup} ${data.punchline}`, data);
  }
  if (/^(?:tell me )?(?:a )?(?:random )?fact$/i.test(text)) {
    const { getFact } = await import("./utility-skills.mjs");
    const data = await getFact();
    return result("fact", failed(data) || String(data.fact || "No fact returned."), data);
  }

  const study = studyCommand(text);
  if (study) {
    if (!(study.hours >= 0.5 && study.hours <= 12)) return result("study_planner", "Choose between 0.5 and 12 study hours per day.");
    const data = planStudy({ subject: clean(study.subject, 100), hours: study.hours, topics: [] });
    if (data.error) return result("study_planner", data.error, data);
    const firstDay = data.schedule?.[0];
    const sessions = firstDay?.sessions?.map((session) => `${session.duration} ${session.topic}`).join(", ");
    return result("study_planner", `${clean(study.subject, 100)} study template: ${data.sessions_per_day} Pomodoros/day (${data.focus_minutes_per_day} min focus + ${data.break_minutes_per_day} min breaks) within your ${data.hours_per_day}-hour daily budget for ${data.days_until_exam} days; ${data.pomodoro_sessions} planned sessions. Detailed entries cover ${data.detailed_schedule_days} days (${data.detailed_pomodoro_sessions} sessions). First day: ${sessions || "not generated"}. Review and adjust this deterministic template yourself.`, data);
  }

  if (/\bworkout\b/i.test(text) && /\b(?:plan|create|make|beginner|intermediate|advanced)\b/i.test(text)) {
    const level = ["beginner", "intermediate", "advanced"].find((item) => new RegExp(item, "i").test(text)) || "beginner";
    const goal = /weight\s*loss/i.test(text) ? "weight_loss" : /muscle|strength/i.test(text) ? "muscle" : "general";
    const days = Number(text.match(/(\d+)\s*days?/i)?.[1] || 3);
    const duration = Number(text.match(/(\d+)\s*(?:min|minutes)/i)?.[1] || 30);
    if (days < 1 || days > 7 || duration < 10 || duration > 120) return result("workout_planner", "Choose 1–7 days and 10–120 minutes per session.");
    const data = planWorkout({ goal, level, days, duration });
    const exercises = data.schedule?.[0]?.workout?.join("; ");
    return result("workout_planner", `${level} ${goal.replace("_", " ")} template: ${days} days, ${duration} minutes/session. Session 1: ${exercises}. General template only—use safe form and adapt it to your health and experience.`, data);
  }

  if (/\b(?:recipe|cook)\b/i.test(text) && /\b(?:find|suggest|easy|indian|italian|chinese|western|dessert|recipe)\b/i.test(text)) {
    const cuisine = ["indian", "italian", "chinese", "western", "dessert"].find((item) => new RegExp(item, "i").test(text)) || "any";
    const difficulty = ["easy", "medium", "hard"].find((item) => new RegExp(item, "i").test(text)) || "any";
    const data = findRecipe({ cuisine, difficulty, ingredients: [] });
    const recipes = (data.recipes || []).map((recipe) => `${recipe.name} (${recipe.time}, ${recipe.difficulty})`).join("; ");
    return result("recipe_finder", recipes ? `Built-in ${cuisine} suggestions: ${recipes}. Check ingredients and allergens yourself.` : "No recipe in the small built-in collection matches that filter.", data);
  }

  match = text.match(/^draft\s+(?:an?\s+)?email\s+to\s+([^\s]+)(?:\s+(?:about|saying|that))?\s+(.+)$/i);
  if (match) {
    const to = clean(match[1], 120);
    const body = clean(match[2], 1500);
    const tone = /\burgent\b/i.test(text) ? "urgent" : /\bcasual\b/i.test(text) ? "casual" : /\bformal\b/i.test(text) ? "formal" : /\bfollow.?up\b/i.test(text) ? "followup" : "professional";
    const data = createEmailDraft({ to, subject: body.slice(0, 80), body, tone });
    return result("email_draft", `Draft only—nothing was sent.\nTo: ${to}\nSubject: ${body.slice(0, 80)}\n\n${data.body}`, data);
  }

  match = text.match(/^analy[sz]e\s+sentiment\s*[:,-]?\s+(.+)$/i);
  if (match) {
    const data = analyzeSentiment({ text: clean(match[1], 2000) });
    return result("sentiment", `Rule-based sentiment: ${data.sentiment} (score ${data.score}, confidence indicator ${data.confidence}). This lexical estimate is not a psychological assessment.`, data);
  }
  match = text.match(/^analy[sz]e\s+text\s*[:,-]?\s+(.+)$/i);
  if (match) {
    const data = analyzeText({ text: clean(match[1], 4000) });
    return result("text_analysis", `Text analysis: ${data.word_count} words, ${data.sentence_count} sentences, ${data.unique_words} unique terms; readability ${data.readability_score} (${data.readability_level}).`, data);
  }

  return null;
}
