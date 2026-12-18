/**
 * J.A.R.V.I.S. — AI Skills
 * Code Runner, Text-to-Speech, Sentiment Analysis, etc.
 */

// ═══════════════════════════════════════════
// CODE RUNNER — Execute code snippets
// ═══════════════════════════════════════════
export async function runCode({ code, language = "javascript" }) {
  const startTime = Date.now();

  try {
    if (language === "javascript" || language === "js") {
      // Safe JS execution
      const logs = [];
      const originalLog = console.log;
      console.log = (...args) => logs.push(args.map(a => typeof a === "object" ? JSON.stringify(a) : String(a)).join(" "));

      let result;
      try {
        // Wrap in async function to support await
        result = await Function(`"use strict"; return (async () => { ${code} })()`)();
      } finally {
        console.log = originalLog;
      }

      return {
        language: "javascript",
        success: true,
        output: logs.join("\n") || (result !== undefined ? String(result) : "No output"),
        result: result !== undefined ? result : null,
        execution_time: `${Date.now() - startTime}ms`
      };
    }

    if (language === "python" || language === "py") {
      // Python execution via subprocess (if available)
      const { execSync } = await import("node:child_process");
      const fs = await import("node:fs");
      const os = await import("node:os");
      const path = await import("node:path");

      const tmpFile = path.join(os.tmpdir(), `jarvis_${Date.now()}.py`);
      fs.writeFileSync(tmpFile, code);

      try {
        const output = execSync(`python3 ${tmpFile} 2>&1`, { timeout: 10000, encoding: "utf8" });
        return {
          language: "python",
          success: true,
          output: output.trim(),
          execution_time: `${Date.now() - startTime}ms`
        };
      } finally {
        fs.unlinkSync(tmpFile);
      }
    }

    return { error: `Language "${language}" not supported. Use: javascript, python` };
  } catch (err) {
    return {
      language,
      success: false,
      error: err.message,
      execution_time: `${Date.now() - startTime}ms`
    };
  }
}

// ═══════════════════════════════════════════
// SENTIMENT ANALYSIS (rule-based + LLM)
// ═══════════════════════════════════════════
export function analyzeSentiment({ text }) {
  const positiveWords = new Set([
    "good","great","excellent","amazing","wonderful","fantastic","love","happy",
    "joy","beautiful","awesome","perfect","best","nice","cool","fantastic",
    "brilliant","outstanding","superb","magnificent","thrilled","delighted",
    "pleased","grateful","thankful","excited","enthusiastic","optimistic"
  ]);

  const negativeWords = new Set([
    "bad","terrible","horrible","awful","worst","hate","sad","angry",
    "ugly","boring","poor","disappointing","frustrated","annoyed",
    "disgusting","dreadful","miserable","unhappy","upset","furious",
    "disappointed","regret","sorrow","grief","pain","suffering"
  ]);

  const intensifiers = new Set(["very","extremely","incredibly","absolutely","totally","really"]);
  const negators = new Set(["not","no","never","neither","nobody","nothing","nowhere","nor","hardly","barely"]);

  const words = text.toLowerCase().split(/\W+/).filter(w => w.length > 0);

  let score = 0;
  let negation = false;

  for (let i = 0; i < words.length; i++) {
    const word = words[i];

    if (negators.has(word)) { negation = true; continue; }
    if (intensifiers.has(word)) { score *= 1.5; continue; }

    if (positiveWords.has(word)) {
      score += negation ? -1 : 1;
      negation = false;
    } else if (negativeWords.has(word)) {
      score += negation ? 1 : -1;
      negation = false;
    }
  }

  const normalized = Math.max(-1, Math.min(1, score / Math.max(words.length * 0.1, 1)));

  return {
    text: text.substring(0, 200),
    sentiment: normalized > 0.1 ? "positive" : normalized < -0.1 ? "negative" : "neutral",
    score: normalized.toFixed(3),
    confidence: Math.min(Math.abs(normalized) * 100, 95).toFixed(0) + "%",
    label: normalized > 0.3 ? "😊 Positive" : normalized < -0.3 ? "😔 Negative" : "😐 Neutral"
  };
}

// ═══════════════════════════════════════════
// TEXT TO SPEECH (Web Speech API info)
// ═══════════════════════════════════════════
export function getTTSConfig({ text, language = "en-US", rate = 1, pitch = 1 }) {
  return {
    text: text.substring(0, 5000),
    language,
    rate: Math.max(0.1, Math.min(10, rate)),
    pitch: Math.max(0, Math.min(2, pitch)),
    instructions: "Use Web Speech API: speechSynthesis.speak(new SpeechSynthesisUtterance(text))",
    estimated_duration: `${(text.length / 15).toFixed(1)} seconds`
  };
}

// ═══════════════════════════════════════════
// NAME GENERATOR — Creative names
// ═══════════════════════════════════════════
export function generateName({ type = "username", style = "cool", count = 5 }) {
  const prefixes = {
    cool: ["Shadow", "Dark", "Cyber", "Neon", "Storm", "Frost", "Blaze", "Void", "Iron", "Steel"],
    cute: ["Fluffy", "Sunny", "Bunny", "Sparkle", "Twinkle", "Pudding", "Cookie", "Muffin"],
    tech: ["Quantum", "Neural", "Cyber", "Digital", "Binary", "Code", "Pixel", "Data"],
    fantasy: ["Dragon", "Phoenix", "Wizard", "Mystic", "Crystal", "Enchanted", "Celestial"]
  };

  const suffixes = {
    username: ["X", "Pro", "Master", "Guru", "Ninja", "Star", "King", "Queen", "Lord", "Ace"],
    brand: ["Labs", "Tech", "Studio", "Works", "Hub", "Zone", "Forge", "Wave"],
    character: ["Hunter", "Walker", "Rider", "Keeper", "Weaver", "Shaper", "Speaker"]
  };

  const p = prefixes[style] || prefixes.cool;
  const s = suffixes[type] || suffixes.username;

  const names = [];
  for (let i = 0; i < count; i++) {
    const prefix = p[Math.floor(Math.random() * p.length)];
    const suffix = s[Math.floor(Math.random() * s.length)];
    const num = Math.random() > 0.5 ? Math.floor(Math.random() * 999) : "";
    names.push(`${prefix}${suffix}${num}`);
  }

  return { type, style, names };
}

// ═══════════════════════════════════════════
// ROMAN NUMERAL CONVERTER
// ═══════════════════════════════════════════
export function romanNumeral({ input }) {
  const toRoman = (num) => {
    if (num < 1 || num > 3999) return "Out of range (1-3999)";
    const values = [1000,900,500,400,100,90,50,40,10,9,5,4,1];
    const symbols = ["M","CM","D","CD","C","XC","L","XL","X","IX","V","IV","I"];
    let result = "";
    for (let i = 0; i < values.length; i++) {
      while (num >= values[i]) { result += symbols[i]; num -= values[i]; }
    }
    return result;
  };

  const fromRoman = (str) => {
    const values = { M:1000, D:500, C:100, L:50, X:10, V:5, I:1 };
    let result = 0;
    for (let i = 0; i < str.length; i++) {
      const current = values[str[i]];
      const next = values[str[i + 1]];
      result += current < next ? -current : current;
    }
    return result;
  };

  const str = String(input).trim();
  if (/^\d+$/.test(str)) {
    return { input: str, type: "number", roman: toRoman(parseInt(str)) };
  } else if (/^[IVXLCDM]+$/i.test(str)) {
    return { input: str, type: "roman", number: fromRoman(str.toUpperCase()) };
  }
  return { error: "Enter a number (1-3999) or roman numeral (I, V, X, L, C, D, M)" };
}

// ═══════════════════════════════════════════
// AGE CALCULATOR
// ═══════════════════════════════════════════
export function calculateAge({ birthdate }) {
  try {
    const birth = new Date(birthdate);
    const now = new Date();

    let years = now.getFullYear() - birth.getFullYear();
    let months = now.getMonth() - birth.getMonth();
    let days = now.getDate() - birth.getDate();

    if (days < 0) { months--; days += new Date(now.getFullYear(), now.getMonth(), 0).getDate(); }
    if (months < 0) { years--; months += 12; }

    const totalDays = Math.floor((now - birth) / (1000 * 60 * 60 * 24));
    const totalHours = totalDays * 24;
    const totalMinutes = totalHours * 60;

    // Next birthday
    const nextBirthday = new Date(now.getFullYear(), birth.getMonth(), birth.getDate());
    if (nextBirthday < now) nextBirthday.setFullYear(nextBirthday.getFullYear() + 1);
    const daysUntilBirthday = Math.ceil((nextBirthday - now) / (1000 * 60 * 60 * 24));

    return {
      birthdate: birth.toISOString().split("T")[0],
      age: { years, months, days },
      total_days: totalDays.toLocaleString(),
      total_hours: totalHours.toLocaleString(),
      total_minutes: totalMinutes.toLocaleString(),
      next_birthday: nextBirthday.toISOString().split("T")[0],
      days_until_birthday: daysUntilBirthday,
      zodiac: getZodiac(birth.getMonth() + 1, birth.getDate())
    };
  } catch (err) {
    return { error: "Invalid date format. Use YYYY-MM-DD" };
  }
}

function getZodiac(month, day) {
  const zodiacs = [
    [1,20,"Capricorn"],[2,19,"Aquarius"],[3,21,"Pisces"],[4,20,"Aries"],
    [5,21,"Taurus"],[6,21,"Gemini"],[7,23,"Cancer"],[8,23,"Leo"],
    [9,23,"Virgo"],[10,23,"Libra"],[11,22,"Scorpio"],[12,22,"Sagittarius"],[12,32,"Capricorn"]
  ];
  for (const [m, d, sign] of zodiacs) {
    if (month === m && day < d) return sign;
    if (month === m && d === 32) return sign;
  }
  return "Unknown";
}

// ═══════════════════════════════════════════
// EMOJI PICKER
// ═══════════════════════════════════════════
export function findEmoji({ text }) {
  const emojiMap = {
    happy: "😊", sad: "😢", angry: "😠", love: "❤️", laugh: "😂",
    fire: "🔥", star: "⭐", check: "✅", cross: "❌", warning: "⚠️",
    idea: "💡", money: "💰", time: "⏰", phone: "📱", computer: "💻",
    music: "🎵", movie: "🎬", food: "🍕", coffee: "☕", beer: "🍺",
    travel: "✈️", car: "🚗", house: "🏠", work: "💼", study: "📚",
    sports: "⚽", game: "🎮", book: "📖", art: "🎨", science: "🔬",
    weather_sun: "☀️", weather_rain: "🌧️", weather_snow: "❄️",
    animal_dog: "🐶", animal_cat: "🐱", flower: "🌹", tree: "🌳",
    baby: "👶", party: "🎉", gift: "🎁", heart: "💚", brain: "🧠",
    robot: "🤖", alien: "👽", ghost: "👻", zombie: "🧟", devil: "😈",
    thumbs_up: "👍", thumbs_down: "👎", clap: "👏", wave: "👋", pray: "🙏"
  };

  const lower = text.toLowerCase();
  const matches = [];

  for (const [keyword, emoji] of Object.entries(emojiMap)) {
    if (lower.includes(keyword.replace("_", " ")) || lower.includes(keyword)) {
      matches.push({ keyword, emoji });
    }
  }

  // Also match by context
  if (lower.includes("good") || lower.includes("great")) matches.push({ keyword: "positive", emoji: "😊" });
  if (lower.includes("bad") || lower.includes("terrible")) matches.push({ keyword: "negative", emoji: "😢" });
  if (lower.includes("success") || lower.includes("done")) matches.push({ keyword: "success", emoji: "🎉" });

  return {
    text,
    emojis: matches.slice(0, 10),
    suggestion: matches[0]?.emoji || "😊"
  };
}

// ═══════════════════════════════════════════
// LOREM IPSUM GENERATOR
// ═══════════════════════════════════════════
export function generateLorem({ count = 3, type = "paragraphs" }) {
  const words = "lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor incididunt ut labore et dolore magna aliqua enim ad minim veniam quis nostrud exercitation ullamco laboris nisi aliquip ex ea commodo consequat duis aute irure in reprehenderit voluptate velit esse cillum eu fugiat nulla pariatur excepteur sint occaecat cupidatat non proident sunt culpa qui officia deserunt mollit anim id est laborum".split(" ");

  const getRandomWords = (n) => Array.from({ length: n }, () => words[Math.floor(Math.random() * words.length)]).join(" ");

  if (type === "sentences") {
    const sentences = Array.from({ length: count }, () => {
      const sentence = getRandomWords(Math.floor(Math.random() * 10) + 5);
      return sentence.charAt(0).toUpperCase() + sentence.slice(1) + ".";
    });
    return { type, count, text: sentences.join(" ") };
  }

  if (type === "words") {
    return { type, count, text: getRandomWords(count) };
  }

  // Paragraphs
  const paragraphs = Array.from({ length: count }, () => {
    const sentences = Array.from({ length: Math.floor(Math.random() * 4) + 3 }, () => {
      const s = getRandomWords(Math.floor(Math.random() * 10) + 5);
      return s.charAt(0).toUpperCase() + s.slice(1) + ".";
    });
    return sentences.join(" ");
  });

  return { type, count, text: paragraphs.join("\n\n") };
}

// ═══════════════════════════════════════════
// HOURS CALCULATOR
// ═══════════════════════════════════════════
export function calculateHours({ start, end, break_minutes = 0 }) {
  try {
    const [sh, sm] = start.split(":").map(Number);
    const [eh, em] = end.split(":").map(Number);

    let startMin = sh * 60 + sm;
    let endMin = eh * 60 + em;

    // Handle overnight
    if (endMin < startMin) endMin += 24 * 60;

    const totalMin = endMin - startMin - break_minutes;
    const hours = Math.floor(totalMin / 60);
    const minutes = totalMin % 60;

    return {
      start,
      end,
      break: `${break_minutes} min`,
      total: `${hours}h ${minutes}m`,
      decimal_hours: (totalMin / 60).toFixed(2),
      total_minutes: totalMin
    };
  } catch (err) {
    return { error: "Invalid time format. Use HH:MM (24h)" };
  }
}

// ═══════════════════════════════════════════
// SKILL REGISTRY
// ═══════════════════════════════════════════
export const aiSkills = [
  {
    name: "run_code",
    description: "Execute code snippets (JavaScript, Python)",
    category: "code",
    execute: runCode
  },
  {
    name: "sentiment",
    description: "Analyze sentiment of text (positive/negative/neutral)",
    category: "nlp",
    execute: analyzeSentiment
  },
  {
    name: "tts_config",
    description: "Get text-to-speech configuration",
    category: "speech",
    execute: getTTSConfig
  },
  {
    name: "generate_name",
    description: "Generate creative names (username, brand, character)",
    category: "creative",
    execute: generateName
  },
  {
    name: "roman_numeral",
    description: "Convert between numbers and roman numerals",
    category: "math",
    execute: romanNumeral
  },
  {
    name: "calculate_age",
    description: "Calculate age from birthdate with zodiac",
    category: "utility",
    execute: calculateAge
  },
  {
    name: "find_emoji",
    description: "Find relevant emojis for text",
    category: "fun",
    execute: findEmoji
  },
  {
    name: "lorem_ipsum",
    description: "Generate placeholder text",
    category: "creative",
    execute: generateLorem
  },
  {
    name: "calculate_hours",
    description: "Calculate total hours between times",
    category: "utility",
    execute: calculateHours
  }
];
