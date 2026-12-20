# Product Audit — phone-only software engineer ke lens se

**Persona:** creative software engineer, multi-task karta rehta hai, laptop nahi hai —
saara kaam (code likhna/padhna, error debug, notes, automations, voice) phone par hi hota hai.
**Method:** har screen/flow code se verify kiya gaya (2026-12-20, v3.5.2 base).
Har finding: **Abhi kya hai → Problem → Fix → Effort (S/M/L)**.

---

## 1. Chat — developer workflow (sabse bade gaps)

### 1.1 Prompt cap 1000 characters — silent truncation ⚠️ HIGH
- **Abhi:** Android side teen jagah `take(1_000)` — `MarcusStateHolder.kt:98,131,137`. Brain (`brain/api/index.mjs:610`) 4000 tak allow karta hai aur usse zyada par honest error deta hai ("Keep commands under 4000 characters").
- **Problem:** Ek stack trace / error log / code snippet paste karte hi bina bataye 1000 chars par kat jata hai. Dev persona ke liye ye sabse bada daily friction hai.
- **Fix:** Android cap 4000 karo (Brain se match), composer me 3500+ par character counter dikhao. Voice result par bhi wahi limit.
- **Effort: S**

### 1.2 Code block ka alag Copy button nahi ⚠️ HIGH
- **Abhi:** Poore reply ka ek copy hai (`MarcusMessageBubble.kt:446-462`). Fenced code block ek hi SpanStyle me render hota hai, per-block copy nahi.
- **Problem:** Dev jawab me 3 code blocks hon to poora reply copy karke manually code nikaalna padta hai — phone par laptop ka kaam karne wale ke liye slow.
- **Fix:** Markdown builder se fenced blocks ki ranges track karo; har block ke neeche chhota "Copy code" action (copied → check icon, baaki copy pattern jaisa).
- **Effort: M**

### 1.3 Links clickable nahi, tables raw dikhte hain
- **Abhi:** `buildAssistantMarkdown` (line 638) bold/italic/inline-code/fenced/headings/bullets handle karta hai. URLs par koi annotation nahi; `|` tables waise hi print hote hain.
- **Problem:** Engineer ke jawab me links (docs, errors) aur tables (compare/status) aam hain. Raw markdown padhna phone par mushkil.
- **Fix:** URLs ko LinkAnnotation se browser me kholna (S). Tables ke liye simple grid rendering (M) — ya kam se kam pipe-table ko monospace block me daalna taaki align rahe.
- **Effort: S (links) / M (tables)**

### 1.4 Composer mic auto-send karta hai ⚠️
- **Abhi:** `onVoiceResult` (`MarcusStateHolder.kt:134`) transcript ko composer me daal ke turant `submitCommand` kar deta hai.
- **Problem:** Galat suna = galat command turant chala gaya. Dev dictation (code terms, paths) me mishearing aam hai; ChatGPT-style "fill karo, review karo, bhej do" sahi pattern hai.
- **Fix:** Composer mic = sirf text fill; island/wake voice = auto-submit (wo alag flow hai, waisa hi rakho).
- **Effort: S**

### 1.5 Busy hote hue dusra message queue nahi hota
- **Abhi:** Send button busy par Stop ban jata hai; `submitCommand` busy par return kar deta hai. Text likh sakte ho, par bhej nahi sakte jab tak pichhla jawab na aaye.
- **Problem:** Multi-task persona soch ko rokna nahi chahta — "ye bhi pooch lena" wali line likh kar bhool jata hai.
- **Fix:** Option A (simple): busy me bhi Send dikhao, tap karne par text queue ho jaye, pichhla kaam khatam hote hi auto-submit. Option B: busy me text save rakho (abhi bhi rehta hai) + hint "Busy — send after current reply". Option A better UX hai.
- **Effort: M**

### 1.6 Chat history session-only hai
- **Abhi:** `ExecutionStore` in-memory hai ("Bounded session-only… not a persistent queue"). App process kill → saari baatcheet gayab.
- **Problem:** Lamba debug session beech me call aaya, app kill hua — context gaya. Privacy ke liye session-only ek valid choice hai, par power user ke liye history persistence expected hai.
- **Fix (decision chahiye):** Entries ko app-private storage me persist karo (New chat tab bhi clear kare), ya session-only hi rakho. Dono valid; pick ek.
- **Effort: M**

---

## 2. Chat detailing / polish

### 2.1 Scroll up karne par purane messages phir se animate hote hain
- **Abhi:** `rememberEntranceAlpha` per item `remember(key)` hai (line 173). LazyColumn item viewport se bahar jaate hi dispose hota hai; wapas aane par entrance dobara play hota hai.
- **Problem:** Lambi history scroll karte hue messages baar-baar fade/slide karte hain — unprofessional lagta hai.
- **Fix:** Animated ho chuke entry IDs ka set StateHolder/screen level par rakho; sirf naye IDs animate hon.
- **Effort: S/M**

### 2.2 Streaming reveal 4000 chars se zyada par instant pop
- **Abhi:** Latest reply ≤4000 chars par reveal hota hai; bada code dump ek saath pop hota hai.
- **Fix:** Bade replies ke liye line-based reveal ya cap badhao (8000) — typing dots ke baad achanak deewar nahi aayegi.
- **Effort: S**

### 2.3 Edit / Regenerate nahi hai
- **Abhi:** Failed replies par Retry hai (wahi prompt dobara). User apna purana prompt edit karke dobara nahi bhej sakta; successful jawab regenerate nahi hota.
- **Fix:** User bubble par long-press → Edit (composer me prompt wapas, purana jawab hatao ya naya turn banao). Regenerate = latest user prompt resubmit.
- **Effort: M**

### 2.4 Reply ko file me save / chat export nahi
- **Abhi:** Copy (clipboard) hai; `.md`/`.txt` file save ya poori conversation export nahi.
- **Problem:** Phone-only dev ko code baad me laptop par le jana hota hai — file save sabse seedha rasta hai.
- **Fix:** Har assistant reply par "Save" (CreateDocument, .md) + Settings → Data me "Export conversation". Pairing JSON wala file-picker pattern already exists.
- **Effort: S/M**

---

## 3. Island / voice logic

### 3.1 Reboot ke baad island wapas nahi aata ⚠️
- **Abhi:** `BootReceiver` sirf `MarcusForegroundService` + heartbeat chalata hai. `FloatingChatHeadService` (island) boot par start nahi hota — app kholo, toggle karo, tab dot aata hai.
- **Problem:** Subah phone reboot → bola hua "Hey Marcus" kaam nahi karega jab tak app na khule. Reliability gap.
- **Fix:** `island_enabled` pref persist karo toggle par; BootReceiver usey padh ke island service start kare (overlay permission pehle se granted hota hai).
- **Effort: S**

### 3.2 Wake recognizer restart churn (battery)
- **Abhi:** Wake mode me recognizer errors par 500–900ms me restart, bina peeche hataye (backoff nahi). Release hote hi dusra session.
- **Problem:** All-day wake listening = battery drain; OEMs SpeechRecognizer ko kill bhi kar sakte hain jisse loop tight ho jata hai.
- **Fix:** Restart par exponential backoff (0.5s → 1s → 2s → 5s cap) + 10 consecutive failures par wake pause karke dot par ERROR state. Battery settings me pehle se "Unrestricted battery" row hai — sahi direction.
- **Effort: S**

### 3.3 Dot tap target
- **Abhi:** Collapsed dot 48dp wide hai.
- **Problem:** Chalti cycle / ek haath se tap karna mushkil ho sakta hai. Trade-off hai doc-like look vs tap size ka.
- **Fix:** Invisible hit-area badhao (window width 56dp rakho, visual capsule 48dp center me) — look same, tap easy. *(Optional, low priority)*
- **Effort: S**

### 3.4 Already sahi hai ✓
5s idle fold, approval par auto-expand, tap-to-talk, status-row anchor — v3.5.1/v3.5.2 ke baad ye flows coherent hain. Sandbox receipts me truncation marker ("[Output truncated by Marcus]") already honest hai.

---

## 4. Settings detailing (page-wise)

### 4.1 Brief par "generated at" time nahi dikhta
- **Abhi:** Brief card me sirf text + "Uses AI / Phone data only". Kab bana — pata nahi.
- **Fix:** Neeche chhoti line: "Generated 08:02 · Refresh for latest". **Effort: S**

### 4.2 Automation list me search/refresh nahi
- **Abhi:** Memory me search hai; Automation me sirf pehli baar load. List lambi ho to dhundna mushkil; manual refresh button bhi nahi.
- **Fix:** Memory jaisa search field + Refresh button (dono pages par consistent). **Effort: S**

### 4.3 Memory edit nahi (sirf add/delete)
- **Abhi:** Brain API me GET/POST/DELETE hi hai (`/api/memory`), PATCH nahi. Android client me bhi edit nahi.
- **Fix options:** (A) Brain me PATCH endpoint + Android Edit button (clean, dono side change) (B) Android-only: edit = purana delete + naya save, UI me honestly "Edit (delete + save)" na bolke sirf kaam kare — par ID/createdAt badal jayega. (A) sahi hai.
- **Effort: M (Brain+Android)**

### 4.4 Advanced pairing fields par validation nahi
- **Abhi:** Brain URL / token fields kuch bhi save kar dete hain; khali dono = Remove pairing (smajhdari hai). Galat URL save → baad me confusing errors.
- **Fix:** Save se pehle basic URL check (http/https + host), galat ho to inline error. Token par sirf trim (abhi hai). **Effort: S**

### 4.5 Contacts row ka state composition par depend hai (minor)
- **Abhi:** Device access me contacts row `checkSelfPermission` seedha composition me leta hai (baaki rows `StarkPhoneState` flow se). PhoneState change par recompose hota hai isliye practically theek rehta hai, par pattern inconsistent hai.
- **Fix:** Contacts granted state bhi StarkPhoneState me daalo ya row ko `remember(phoneState, ON_RESUME)` lifecycle se refresh karo. **Effort: S**

### 4.6 Already sahi hai ✓
Delete confirmations (exact text ke saath), honest unconfirmed states, empty states, "Open Connections" error jumps, accent switches, tab animations — ye sab professional level par hai.

---

## 5. Brain / API side (engineer lens)

### 5.1 Android 1000 vs Brain 4000 mismatch
Upar 1.1 dekho — fix Android side se, Brain already sahi hai.

### 5.2 `/api/perception/describe` exists, Android use nahi karta
- **Abhi:** Brain me perception describe endpoint + `vision` tier (`JARVIS_LLM_VISION_MODEL`, `JARVIS_REMOTE_VISION_ENABLED`) hai. Android client me koi perception call nahi — composer me image attach ka koi raasta nahi.
- **Problem:** Phone-only dev ka sabse bada missing tool: **screenshot bhejo → "ye error hai, fix batao"**. Bina laptop ke ye workflow roz ka hai.
- **Fix (bada):** Composer me attach (image picker) → image downscale/compress → perception describe ya chat me image bhej kar vision model se jawab. Prerequisite: Brain par vision model env configure ho (warna honest 503/error dikhega). Android side se endpoint already ready hai.
- **Effort: L**

### 5.3 Memory PATCH missing
Upar 4.3 dekho.

### 5.4 Already sahi hai ✓
Device-token pairing (JSON), spending guard fail-closed, honest receipts har jagah, sandbox truncation markers, 219 Brain tests. Server side ka discipline achha hai — gaps zyadatar Android UX me hain.

---

## 6. Power-user capabilities — roadmap (order me)

| # | Capability | Kyun (phone-only dev) | Effort |
|---|---|---|---|
| 1 | Prompt cap 4000 + counter | Roz ka paste/debug workflow | S |
| 2 | Per-code-block copy | Code nikaalna roz ka kaam | M |
| 3 | Mic = fill, not send | Galat command se bachav | S |
| 4 | Clickable links | Docs/errors kholna | S |
| 5 | Save reply to file (.md) | Laptop par le jane ka rasta | S |
| 6 | Boot par island restore | Reliability | S |
| 7 | Entrance replay fix | Scroll polish | S/M |
| 8 | Brief timestamp, URL validation, automation search | Chhoti detailing | S |
| 9 | Queue while busy | Multi-task soch na ruke | M |
| 10 | Edit prompt / Regenerate | ChatGPT-level control | M |
| 11 | Memory edit (Brain PATCH + UI) | Memory management poori | M |
| 12 | Chat history persist (ya session-only confirm) | Lamba debug session surakshit | M |
| 13 | Conversation export | Backup/share | M |
| 14 | Image attach → vision jawab | Screenshot debug — sabse bada leap | L |
| 15 | QS tile — pehle se hai ("Ask Marcus" → QuickCommandActivity, fill-review flow ke saath) | Ek tap se quick command | — (exists) |

---

## 7. Pehle se professional parts (chhedo mat)

- Honest receipts: har action ka confirmed/unconfirmed status, kabhi jhooti "done" nahi
- Approval flow: sensitive actions par rukna, exact preview, double-confirm
- Sandbox: ephemeral, approval-gated, truncation markers ke saath
- Pairing: per-device token JSON, revoke = mapping hatao
- Delete dialogs me exact content preview
- Settings copy: plain English, zero fluffy words (v3.3.2 se maintained)
- Brain: fail-closed spending guard, 219 tests

---

*Audit base: Android v3.5.2 (21) + Brain current main. Physical-device behavior
is report ke bahar hai — jo cheezein code se dikh sakti thi, wahi li hain.*
