// Logical Brain-vault labels are compatible with existing Marcus/Jarvis rows.
// External product names are requests, not proof that an OAuth connector delivered anything.
const EXTERNAL_DESTINATIONS = new Set(["notion", "drive", "google drive", "google_drive", "gdrive", "gmail"]);

export function normalizeVaultDestination(value) {
  return String(value || "Marcus").trim().slice(0, 80) || "Marcus";
}

export function isExternalVaultDestination(value) {
  return EXTERNAL_DESTINATIONS.has(String(value || "").trim().toLowerCase());
}

export function vaultReceipt(value) {
  const destination = normalizeVaultDestination(value);
  if (isExternalVaultDestination(destination)) {
    return {
      ok: false,
      status: "blocked",
      destination,
      detail: `${destination} connector is not implemented or connected. Nothing was saved or sent externally.`
    };
  }
  return {
    ok: true,
    status: "done",
    destination,
    detail: `Saved to Brain vault (${destination}). No external delivery was performed.`
  };
}
