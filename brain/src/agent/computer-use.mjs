/**
 * J.A.R.V.I.S. — Computer Use Agent
 * Screenshot → Understand (Vision) → Decide → Act → Repeat
 *
 * Ye agent screen pe kaam karta hai jaise ek insaan:
 * 1. Screenshot leta hai
 * 2. Vision model se poochhta hai "screen pe kya hai?"
 * 3. Decide karta hai "agla step kya hai?"
 * 4. Action perform karta hai (tap, type, scroll)
 * 5. Repeat jab tak task complete na ho jaye
 */
import { llmJSON, llmConfig, ModelUnavailable } from "../llm/index.mjs";
import { SCREEN_SCHEMA, toDataUrl, screenHash } from "../perception/vision.mjs";

const MAX_STEPS = 12;
const MAX_SAME_SCREEN = 3; // Same screen 3 baar dikhe toh stop

/**
 * YouTube search + play karne ke liye specialized flow
 * "R2H video dikhao" → YouTube khole → search → best video choose → play
 */
export async function youtubeAgent(store, { query, deviceId = "auto" }) {
  const steps = [];
  const seenScreens = new Set();
  let sameScreenCount = 0;
  let lastHash = "";

  const addStep = (type, content, extra = {}) => {
    const step = { step: steps.length + 1, type, content, ...extra };
    steps.push(step);
    return step;
  };

  // Step 1: YouTube kholo search query ke saath
  addStep("action", `Opening YouTube: "${query}"`, { tool: "play_youtube", params: { query } });
  const openResult = await executePhoneAction(store, {
    type: "play_youtube",
    query,
    deviceId
  });
  addStep("observation", openResult.success ? "YouTube search page opened" : `Failed: ${openResult.error}`);

  // Wait for page to load
  await sleep(2000);

  // Step 2: Screenshot le
  addStep("action", "Taking screenshot to see search results", { tool: "take_screenshot" });
  const screenshot = await takeScreenshot(store, deviceId);
  if (!screenshot) {
    addStep("observation", "Screenshot failed — cannot see screen");
    return { success: false, steps, reason: "screenshot_failed" };
  }

  // Step 3: Vision se samajho
  addStep("action", "Analyzing search results with vision", { tool: "vision" });
  const screenState = await understandScreen(screenshot);
  if (!screenState) {
    addStep("observation", "Vision analysis failed — no model configured");
    return { success: false, steps, reason: "vision_unavailable" };
  }

  addStep("observation", `Screen: ${screenState.app} — ${screenState.elements?.length || 0} elements found`);

  // Step 4: Best video choose karo
  const videoElements = (screenState.elements || []).filter(e =>
    e.role === "text" || e.role === "other"
  ).filter(e =>
    e.label && e.label.length > 10 // Video titles are usually long
  );

  if (videoElements.length === 0) {
    addStep("observation", "No video results visible — scrolling down");
    await executePhoneAction(store, { type: "ui_scroll", direction: "down", deviceId });
    await sleep(1000);
    // Retry with new screenshot
    const screenshot2 = await takeScreenshot(store, deviceId);
    if (screenshot2) {
      const screen2 = await understandScreen(screenshot2);
      if (screen2) {
        const moreVideos = (screen2.elements || []).filter(e => e.label && e.label.length > 10);
        if (moreVideos.length > 0) {
          const best = pickBestVideo(moreVideos, query);
          addStep("thought", `Found video: "${best.label}" — tapping to play`);
          await executePhoneAction(store, { type: "ui_tap", target: best.label, deviceId });
          addStep("action", `Tapped: "${best.label}"`, { tool: "ui_tap", params: { target: best.label } });
          await sleep(1500);
          addStep("final", `Playing: ${best.label}`);
          return { success: true, steps, video: best.label };
        }
      }
    }
    addStep("final", "No videos found after scrolling");
    return { success: false, steps, reason: "no_videos" };
  }

  // Step 5: Best video choose karo aur tap karo
  const bestVideo = pickBestVideo(videoElements, query);
  addStep("thought", `Best video: "${bestVideo.label}" — tapping to play`);

  await executePhoneAction(store, { type: "ui_tap", target: bestVideo.label, deviceId });
  addStep("action", `Tapped: "${bestVideo.label}"`, { tool: "ui_tap", params: { target: bestVideo.label } });

  await sleep(2000);

  // Step 6: Verify play ho raha hai
  const verifyShot = await takeScreenshot(store, deviceId);
  if (verifyShot) {
    const verifyState = await understandScreen(verifyShot);
    if (verifyState) {
      const isPlaying = verifyState.activity?.toLowerCase().includes("play") ||
                       verifyState.activity?.toLowerCase().includes("watch") ||
                       verifyState.text?.toLowerCase().includes("playing");
      if (isPlaying) {
        addStep("final", `✅ Video playing: ${bestVideo.label}`);
        return { success: true, steps, video: bestVideo.label };
      }
    }
  }

  addStep("final", `Tapped video: ${bestVideo.label} (playback may be starting)`);
  return { success: true, steps, video: bestVideo.label };
}

/**
 * General Computer Use Agent
 * Screenshot → Understand → Decide → Act → Repeat
 */
export async function computerUseAgent(store, { goal, deviceId = "auto" }) {
  const steps = [];
  const screenHistory = [];
  let iteration = 0;

  const addStep = (type, content, extra = {}) => {
    const step = { iteration, type, content, ...extra };
    steps.push(step);
    return step;
  };

  addStep("thought", `Goal: ${goal}. Starting computer use loop.`);

  while (iteration < MAX_STEPS) {
    iteration++;

    // Step 1: Screenshot
    addStep("action", "Taking screenshot", { tool: "take_screenshot" });
    const screenshot = await takeScreenshot(store, deviceId);
    if (!screenshot) {
      addStep("observation", "Screenshot failed");
      break;
    }

    // Check for same screen (stuck detection)
    const hash = screenHash(screenshot);
    if (hash === lastHash) {
      sameScreenCount++;
      if (sameScreenCount >= MAX_SAME_SCREEN) {
        addStep("thought", "Same screen detected 3 times — task may be stuck or complete");
        break;
      }
    } else {
      sameScreenCount = 0;
      lastHash = hash;
    }
    screenHistory.push(hash);

    // Step 2: Understand screen
    addStep("action", "Analyzing screen with vision", { tool: "vision" });
    const screenState = await understandScreen(screenshot);
    if (!screenState) {
      addStep("observation", "Vision model unavailable — cannot analyze screen");
      break;
    }

    addStep("observation", `Screen: ${screenState.app} | ${screenState.activity || "unknown"} | ${screenState.elements?.length || 0} elements`);

    // Step 3: Decide next action using LLM
    addStep("action", "Deciding next action", { tool: "llm_decide" });
    const decision = await decideNextAction(goal, screenState, steps, iteration);

    if (!decision) {
      addStep("thought", "Could not decide next action");
      break;
    }

    if (decision.done) {
      addStep("final", decision.summary || "Task complete");
      return { success: true, steps, summary: decision.summary };
    }

    // Step 4: Execute action
    addStep("thought", decision.reasoning);
    addStep("action", `${decision.action}: ${JSON.stringify(decision.params)}`, {
      tool: decision.action,
      params: decision.params
    });

    const result = await executePhoneAction(store, {
      type: decision.action,
      ...decision.params,
      deviceId
    });

    addStep("observation", result.success ? "Action executed" : `Failed: ${result.error}`);

    // Wait for screen to update
    await sleep(1500);
  }

  addStep("final", `Stopped after ${iteration} iterations`);
  return { success: false, steps, reason: "max_iterations" };
}

/**
 * Vision model se screen samjho
 */
async function understandScreen(screenshotBase64) {
  try {
    const config = llmConfig();
    if (!config.enabled || !config.apiKey) return null;

    const result = await llmJSON({
      model: config.visionModel || "gpt-4o",
      messages: [{
        role: "user",
        content: [
          { type: "text", text: "Analyze this Android screenshot. Return JSON with: app (current app name), activity (what's happening), text (visible text summary), elements (array of {label, role, bounds} for interactive elements). Be precise about button/input/text labels." },
          { type: "image_url", image_url: { url: toDataUrl(screenshotBase64) } }
        ]
      }],
      schema: SCREEN_SCHEMA,
      temperature: 0.1
    });
    return result;
  } catch (err) {
    console.warn("[ComputerUse] Vision failed:", err.message);
    return null;
  }
}

/**
 * LLM se agla action decide karwao
 */
async function decideNextAction(goal, screenState, history, iteration) {
  try {
    const config = llmConfig();
    if (!config.enabled || !config.apiKey) return null;

    const recentSteps = history.slice(-6).map(s =>
      `[${s.type}] ${s.content}`
    ).join("\n");

    const prompt = `You are controlling an Android phone to complete a task.

GOAL: ${goal}

CURRENT SCREEN:
- App: ${screenState.app}
- Activity: ${screenState.activity || "unknown"}
- Visible text: ${screenState.text || "none"}
- Elements: ${JSON.stringify(screenState.elements || [])}

RECENT STEPS:
${recentSteps}

Iteration: ${iteration}/${MAX_STEPS}

Decide the NEXT action. Respond with JSON:
{
  "done": false,
  "action": "ui_tap|ui_scroll|type_text|go_back|go_home",
  "params": { "target": "element label", "direction": "down", "text": "text to type" },
  "reasoning": "why this action"
}

If the goal is complete, respond:
{ "done": true, "summary": "what was accomplished" }

Available actions:
- ui_tap: tap an element by its exact label from the elements list
- ui_scroll: scroll up or down
- type_text: type into focused input
- go_back: press back button
- go_home: go to home screen`;

    const result = await llmJSON({
      model: config.model || "gpt-4o",
      messages: [{ role: "user", content: prompt }],
      temperature: 0.2
    });

    return result;
  } catch (err) {
    console.warn("[ComputerUse] Decision failed:", err.message);
    return null;
  }
}

/**
 * Pick best video from search results
 */
function pickBestVideo(elements, query) {
  const queryWords = query.toLowerCase().split(/\s+/);

  // Score each element
  const scored = elements.map(e => {
    const label = (e.label || "").toLowerCase();
    let score = 0;

    // Query word matches
    for (const word of queryWords) {
      if (label.includes(word)) score += 10;
    }

    // Prefer longer titles (actual video titles)
    if (label.length > 20) score += 5;
    if (label.length > 40) score += 3;

    // Prefer titles with common video indicators
    if (/\d{4}|part|episode|full|official|hd|4k/i.test(label)) score += 3;

    // Deprioritize channel names, "Shorts", etc.
    if (/shorts|subscribe|channel/i.test(label)) score -= 5;

    return { ...e, score };
  });

  scored.sort((a, b) => b.score - a.score);
  return scored[0] || elements[0];
}

/**
 * Execute action on phone via store
 */
async function executePhoneAction(store, action) {
  try {
    // Create a command that the phone will pick up
    const command = await store.createCommand({
      prompt: `Execute: ${action.type}`,
      device_id: action.deviceId || "auto",
      status: "queued",
      actions: [action],
      source: "computer_use"
    });
    return { success: true, commandId: command?.id };
  } catch (err) {
    return { success: false, error: err.message };
  }
}

/**
 * Take screenshot via store
 */
async function takeScreenshot(store, deviceId) {
  try {
    const command = await store.createCommand({
      prompt: "Take screenshot",
      device_id: deviceId,
      status: "queued",
      actions: [{ type: "take_screenshot" }],
      source: "computer_use"
    });
    // Wait for screenshot to be captured
    await sleep(1500);
    // In real implementation, screenshot would come back via device heartbeat
    // For now, return a placeholder that triggers vision
    return "placeholder_screenshot";
  } catch (err) {
    return null;
  }
}

function sleep(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}
