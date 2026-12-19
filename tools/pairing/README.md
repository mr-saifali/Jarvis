# Offline one-phone pairing generator

Open **`index.html`** directly in a current browser on a trusted computer. It is a single self-contained HTML file: no install, web server, account, internet connection, external script, browser storage, or network request is used. The embedded QR encoder is qrcode-generator 2.0.4 (MIT); see `LICENSE-qrcode-generator.txt`.

## Exact order

1. Install the Marcus APK that contains QR pairing.
2. On the Android phone, open **Marcus → Settings → Brain pairing → Copy ID**.
3. On the computer, open this generator, paste the Device ID, and confirm the HTTPS Brain URL. The default is `https://marcuss.vercel.app`; a self-hosted URL must also be HTTPS for QR enrollment.
4. Tap **Generate private QR & Vercel JSON**.
5. Copy the generated JSON into **Vercel → your project → Settings → Environment Variables → `JARVIS_DEVICE_TOKENS`**. Select the appropriate environment(s), save, and **redeploy**. Environment changes do not authorize the token until deployment finishes.
   - For a new one-phone setup, paste the whole generated object.
   - If the variable already maps other phones, merge only the generated Device ID/token entry instead of replacing the whole object. This tool does not manage additional devices.
6. After redeployment, on the phone tap **Marcus → Settings → Brain pairing → Scan pairing QR**. Allow camera access when Android asks, scan the computer screen, verify the full Brain URL and Device ID, then tap **Save & connect**.
7. Read the result honestly: registration acceptance, foreground-bridge start, and heartbeat acknowledgement are separate. If registration fails, confirm the Vercel value/deployment and retry **Save & connect**; do not assume pairing succeeded.
8. Tap **Clear private output** on the computer when finished.

A second screen is required only to display the QR. Only the one entered Android phone is enrolled. The phone rejects a QR whose Device ID does not match its own saved ID, so a reinstall/uninstall that clears app data requires a fresh QR for the new ID.

## Security and revocation

- The QR and Vercel JSON contain a password-like bearer token. Do not screenshot, share, upload, commit, print, or send them in chat.
- The generator creates a random credential locally; it does **not** make that credential valid. Only someone who can set the private Vercel environment variable and redeploy can authorize it. There is no public token-minting or enrollment endpoint.
- Android accepts only the versioned payload, a 64-character lowercase hex token, and an HTTPS Brain URL without embedded login details, query, or fragment. It shows a confirmation before replacing saved credentials. Manual/self-hosted configuration remains available as a fallback.
- Existing Android `SharedPreferences` storage and authenticated register/heartbeat/poll/ack behavior are unchanged. The token is never written to Marcus logs by the QR flow.
- To revoke cloud access, remove or replace that Device ID's mapping in `JARVIS_DEVICE_TOKENS` and redeploy. To remove local pairing, clear both manual fields in **Brain pairing** and tap **Remove pairing**; this clears the token and restores the default Brain URL.
- Without Brain pairing, recognized on-device commands can still work, but cloud-dependent chat, schedules, and control are unavailable.

## Tests

From `brain/`, run `node --test test/pairing-generator.test.mjs` or the full `npm test`. The tests execute the actual inline generator source, check its offline/security constraints and payload contract, and verify that its JSON still requires an exact Device ID/token match for Brain registration. Android parser tests are in `android/app/src/test/java/com/jarvis/agent/data/PairingQrTest.kt`.
