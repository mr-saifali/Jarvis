/**
 * J.A.R.V.I.S. — Advanced Phone Skills
 * Screen OCR, App Usage, Smart Reminders, File Ops, Contacts, etc.
 */

// ═══════════════════════════════════════════
// SCREEN OCR — Read text from screenshot
// ═══════════════════════════════════════════
export async function screenOCR({ screenshotBase64 }) {
  try {
    const { llmJSON, llmConfig } = await import("../llm/index.mjs");
    const config = llmConfig();
    if (!config.enabled || !config.apiKey) {
      return { error: "Vision model not configured — add API key" };
    }

    const result = await llmJSON({
      model: config.visionModel || "gpt-4o",
      messages: [{
        role: "user",
        content: [
          { type: "text", text: "Extract ALL visible text from this screenshot. Return JSON: { texts: [{ text, x, y, confidence }], full_text: \"all text joined\" }" },
          { type: "image_url", image_url: { url: `data:image/jpeg;base64,${screenshotBase64}` } }
        ]
      }],
      schema: {
        type: "object",
        properties: {
          texts: { type: "array", items: { type: "object", properties: { text: { type: "string" }, confidence: { type: "number" } } } },
          full_text: { type: "string" }
        }
      },
      temperature: 0.1
    });
    return result;
  } catch (err) {
    return { error: `OCR failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// SMART REMINDERS — Context-aware
// ═══════════════════════════════════════════
export function createSmartReminder({ text, type = "time", time, location, condition, priority = "normal" }) {
  const reminder = {
    id: `rem_${Date.now()}`,
    text,
    type, // time, location, condition, recurring
    time: time || null,
    location: location || null,
    condition: condition || null, // e.g., "battery < 20", "wifi connected"
    priority, // low, normal, high, urgent
    created_at: new Date().toISOString(),
    triggered: false,
    repeat: null
  };

  // Auto-set repeat for recurring reminders
  if (type === "recurring") {
    reminder.repeat = { interval: "daily", time: time || "09:00" };
  }

  return {
    reminder,
    message: `Reminder set: "${text}"${time ? ` at ${time}` : ""}${location ? ` at ${location}` : ""}`
  };
}

export function checkReminders(reminders, context = {}) {
  const now = new Date();
  const triggered = [];

  for (const rem of reminders) {
    if (rem.triggered) continue;

    // Time-based
    if (rem.type === "time" && rem.time) {
      const remTime = new Date(rem.time);
      if (now >= remTime && now - remTime < 60000) { // Within 1 minute
        triggered.push(rem);
        rem.triggered = true;
      }
    }

    // Location-based (simplified)
    if (rem.type === "location" && rem.location && context.location) {
      if (context.location.includes(rem.location.toLowerCase())) {
        triggered.push(rem);
        rem.triggered = true;
      }
    }

    // Condition-based
    if (rem.type === "condition" && rem.condition && context.battery !== undefined) {
      const match = rem.condition.match(/battery\s*<\s*(\d+)/);
      if (match && context.battery < parseInt(match[1])) {
        triggered.push(rem);
        rem.triggered = true;
      }
    }
  }

  return triggered;
}

// ═══════════════════════════════════════════
// APP USAGE ANALYTICS
// ═══════════════════════════════════════════
export function analyzeAppUsage(usageData) {
  if (!usageData || !usageData.length) {
    return { error: "No usage data available" };
  }

  const sorted = [...usageData].sort((a, b) => (b.minutes || 0) - (a.minutes || 0));
  const totalMinutes = sorted.reduce((sum, app) => sum + (app.minutes || 0), 0);
  const totalHours = (totalMinutes / 60).toFixed(1);

  return {
    total_screen_time: `${totalHours} hours`,
    total_minutes: totalMinutes,
    top_apps: sorted.slice(0, 10).map(app => ({
      name: app.name,
      time: `${(app.minutes / 60).toFixed(1)}h`,
      percentage: `${((app.minutes / totalMinutes) * 100).toFixed(1)}%`,
      icon: app.icon || "📱"
    })),
    category_breakdown: categorizeApps(sorted),
    insights: generateUsageInsights(sorted, totalMinutes)
  };
}

function categorizeApps(apps) {
  const categories = {
    social: ["instagram", "whatsapp", "telegram", "twitter", "facebook", "snapchat"],
    entertainment: ["youtube", "netflix", "spotify", "hotstar", "prime"],
    productivity: ["gmail", "outlook", "notion", "docs", "sheets"],
    games: ["pubg", "freefire", "candy", "among", "clash"],
    shopping: ["amazon", "flipkart", "myntra", "zomato", "swiggy"],
    education: ["byju", "unacademy", "coursera", "khan"]
  };

  const result = {};
  for (const [cat, apps] of Object.entries(categories)) {
    const catApps = apps.filter(a =>
      apps.some(app => app.toLowerCase().includes(a))
    );
    if (catApps.length) result[cat] = catApps;
  }
  return result;
}

function generateUsageInsights(apps, totalMinutes) {
  const insights = [];
  if (totalMinutes > 360) insights.push("⚠️ Screen time is over 6 hours — consider taking breaks");
  if (totalMinutes > 120) insights.push("📊 You've been on your phone for over 2 hours today");

  const socialTime = apps.filter(a =>
    ["instagram", "whatsapp", "telegram", "twitter", "facebook"].some(s =>
      a.name?.toLowerCase().includes(s)
    )
  ).reduce((sum, a) => sum + (a.minutes || 0), 0);

  if (socialTime > 120) insights.push("📱 Social media usage is high — try limiting to 1 hour");

  const topApp = apps[0];
  if (topApp && topApp.minutes > 60) {
    insights.push(`🎯 Most used app: ${topApp.name} (${(topApp.minutes / 60).toFixed(1)}h)`);
  }

  return insights;
}

// ═══════════════════════════════════════════
// CONTACT OPERATIONS
// ═══════════════════════════════════════════
export function searchContacts(contacts, query) {
  if (!contacts || !contacts.length) return { results: [], message: "No contacts available" };

  const q = query.toLowerCase();
  const results = contacts.filter(c =>
    c.name?.toLowerCase().includes(q) ||
    c.phone?.includes(q) ||
    c.email?.toLowerCase().includes(q)
  );

  return {
    query,
    count: results.length,
    contacts: results.slice(0, 10).map(c => ({
      name: c.name,
      phone: c.phone,
      email: c.email || null,
      relation: c.relation || null
    }))
  };
}

// ═══════════════════════════════════════════
// BATTERY OPTIMIZER
// ═══════════════════════════════════════════
export function getBatteryTips({ battery, charging, temperature, screen_brightness, apps }) {
  const tips = [];

  if (battery < 20 && !charging) {
    tips.push({ priority: "urgent", tip: "🔋 Battery below 20% — enable Battery Saver", action: "set_battery_saver" });
  }

  if (screen_brightness > 80) {
    tips.push({ priority: "high", tip: `☀️ Screen brightness ${screen_brightness}% — reduce to 50% to save battery`, action: "set_brightness" });
  }

  if (temperature > 35) {
    tips.push({ priority: "high", tip: `🌡️ Phone temperature ${temperature}°C — close heavy apps`, action: null });
  }

  if (apps && apps.length > 5) {
    const heavyApps = apps.filter(a => a.battery_drain > 5);
    if (heavyApps.length) {
      tips.push({
        priority: "normal",
        tip: `📱 Heavy battery apps: ${heavyApps.map(a => a.name).join(", ")} — consider closing them`,
        action: null
      });
    }
  }

  if (battery > 80 && charging) {
    tips.push({ priority: "low", tip: "✅ Battery is healthy — unplug when fully charged to preserve battery life", action: null });
  }

  return {
    battery,
    status: battery > 80 ? "Excellent" : battery > 50 ? "Good" : battery > 20 ? "Low" : "Critical",
    tips,
    estimated_screen_time: estimateScreenTime(battery, screen_brightness)
  };
}

function estimateScreenTime(battery, brightness) {
  // Rough estimate: 1% battery ≈ 3-5 minutes screen time
  const baseMinutes = battery * 4;
  const brightnessFactor = brightness > 70 ? 0.7 : brightness > 40 ? 0.85 : 1;
  const estimated = Math.floor(baseMinutes * brightnessFactor);
  return `${Math.floor(estimated / 60)}h ${estimated % 60}m`;
}

// ═══════════════════════════════════════════
// FOCUS MODE
// ═══════════════════════════════════════════
export function getFocusModeConfig({ duration_minutes = 25, block_apps = [], allow_calls = true }) {
  return {
    mode: "focus",
    duration: duration_minutes,
    start_time: new Date().toISOString(),
    end_time: new Date(Date.now() + duration_minutes * 60000).toISOString(),
    settings: {
      dnd_enabled: true,
      blocked_apps: block_apps.length ? block_apps : ["instagram", "youtube", "twitter", "facebook"],
      allowed_calls: allow_calls,
      allowed_contacts: allow_calls ? ["emergency"] : [],
      notification_summary: true
    },
    message: `🎯 Focus mode ON for ${duration_minutes} minutes. Distractions blocked. Stay focused!`
  };
}

// ═══════════════════════════════════════════
// FILE OPERATIONS
// ═══════════════════════════════════════════
export function organizeFiles(files) {
  if (!files || !files.length) return { organized: [], message: "No files to organize" };

  const categories = {
    images: [], videos: [], documents: [], audio: [], archives: [], other: []
  };

  for (const file of files) {
    const ext = file.name?.split(".").pop()?.toLowerCase() || "";
    if (["jpg", "jpeg", "png", "gif", "webp", "bmp"].includes(ext)) categories.images.push(file);
    else if (["mp4", "mkv", "avi", "mov", "wmv"].includes(ext)) categories.videos.push(file);
    else if (["pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt"].includes(ext)) categories.documents.push(file);
    else if (["mp3", "wav", "flac", "aac", "ogg"].includes(ext)) categories.audio.push(file);
    else if (["zip", "rar", "7z", "tar", "gz"].includes(ext)) categories.archives.push(file);
    else categories.other.push(file);
  }

  return {
    total_files: files.length,
    categories: Object.fromEntries(
      Object.entries(categories).map(([k, v]) => [k, { count: v.length, size: formatSize(v.reduce((s, f) => s + (f.size || 0), 0)) }])
    ),
    largest_files: [...files].sort((a, b) => (b.size || 0) - (a.size || 0)).slice(0, 5).map(f => ({
      name: f.name,
      size: formatSize(f.size || 0)
    }))
  };
}

function formatSize(bytes) {
  if (bytes === 0) return "0 B";
  const k = 1024;
  const sizes = ["B", "KB", "MB", "GB", "TB"];
  const i = Math.floor(Math.log(bytes) / Math.log(k));
  return parseFloat((bytes / Math.pow(k, i)).toFixed(2)) + " " + sizes[i];
}

// ═══════════════════════════════════════════
// SKILL REGISTRY
// ═══════════════════════════════════════════
export const phoneSkills = [
  {
    name: "screen_ocr",
    description: "Read all visible text from screen screenshot",
    category: "vision",
    sensitive: false,
    execute: screenOCR
  },
  {
    name: "create_reminder",
    description: "Create a smart reminder (time, location, or condition based)",
    category: "productivity",
    sensitive: false,
    execute: createSmartReminder
  },
  {
    name: "analyze_usage",
    description: "Analyze app usage and screen time patterns",
    category: "analytics",
    sensitive: false,
    execute: analyzeAppUsage
  },
  {
    name: "battery_tips",
    description: "Get battery optimization tips",
    category: "utility",
    sensitive: false,
    execute: getBatteryTips
  },
  {
    name: "focus_mode",
    description: "Enable focus mode to block distractions",
    category: "productivity",
    sensitive: true,
    execute: getFocusModeConfig
  },
  {
    name: "organize_files",
    description: "Organize and categorize files",
    category: "files",
    sensitive: false,
    execute: organizeFiles
  }
];
