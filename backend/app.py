"""Jarvis personal browser backend (Python + FastAPI + pip).

Provides HTTPS-only URL resolution (mirroring the Android and Electron
resolvers), on-device history/bookmarks in SQLite, and an optional read-only
bridge to the existing Jarvis Brain /api/agent/browser/resolve endpoint.
"""

from __future__ import annotations

import json
import os
import re
import sqlite3
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel

HOME_URL = "https://www.google.com"
DB_PATH = Path(os.environ.get("JARVIS_BROWSER_DB", "/tmp/jarvis_browser.db"))
BRAIN_URL = os.environ.get("JARVIS_BRAIN_URL", "https://marcuss.vercel.app").rstrip("/")
BRAIN_TOKEN = os.environ.get("JARVIS_DEVICE_TOKEN", "")

KNOWN_SITES = [
    ("youtube", "https://www.youtube.com"),
    ("gmail", "https://mail.google.com"),
    ("google drive", "https://drive.google.com"),
    ("google docs", "https://docs.google.com"),
    ("google maps", "https://maps.google.com"),
    ("google translate", "https://translate.google.com"),
    ("google classroom", "https://classroom.google.com"),
    ("google news", "https://news.google.com"),
    ("wikipedia", "https://en.wikipedia.org"),
    ("spotify", "https://open.spotify.com"),
    ("github", "https://github.com"),
    ("notion", "https://www.notion.so"),
    ("whatsapp", "https://web.whatsapp.com"),
    ("telegram", "https://web.telegram.org"),
    ("instagram", "https://www.instagram.com"),
    ("facebook", "https://www.facebook.com"),
    ("x.com", "https://x.com"),
    ("twitter", "https://x.com"),
    ("reddit", "https://www.reddit.com"),
    ("amazon", "https://www.amazon.in"),
    ("flipkart", "https://www.flipkart.com"),
    ("irctc", "https://www.irctc.co.in"),
    ("khan academy", "https://www.khanacademy.org"),
    ("ncert", "https://ncert.nic.in"),
    ("chatgpt", "https://chat.openai.com"),
    ("gemini", "https://gemini.google.com"),
    ("claude", "https://claude.ai"),
    ("perplexity", "https://www.perplexity.ai"),
]
ENGINE_PATTERNS = [
    (re.compile(r"\byoutube\b|\byt\b", re.I), "https://www.youtube.com/results?search_query=%s"),
    (re.compile(r"wikipedia|\bwiki\b", re.I), "https://en.wikipedia.org/wiki/Special:Search?search=%s"),
    (re.compile(r"google|search|dhund|khoj", re.I), "https://www.google.com/search?q=%s"),
    (re.compile(r"maps|navigation", re.I), "https://www.google.com/maps/search/?api=1&query=%s"),
    (re.compile(r"news|khabar|samachar", re.I), "https://news.google.com/search?q=%s"),
    (re.compile(r"amazon", re.I), "https://www.amazon.in/s?k=%s"),
    (re.compile(r"flipkart", re.I), "https://www.flipkart.com/search?q=%s"),
]
CHROME = re.compile(r"^\s*(?:hey\s+)?(?:jarvis|marcus)?\s*(?:browser\s+)?(?:me|mein|pe|par|in|se|ko|to)?\s*", re.I)
LEADING_VERB = re.compile(r"^\s*(?:please\s+)?(?:open|kholo|khol|launch|go\s+to|visit|browse\s+to)\s+", re.I)
TRAILING_VERB = re.compile(
    r"(?:^|\s)(?:kholo|khol|open|launch|chalu|karo|kar|do|dikhao|dekho|dhundo|dhoondho|search\s*karo|search)\s*[.!?]*$",
    re.I,
)
DOMAIN = re.compile(
    r"^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+(?::\d{1,5})?(?:/[^\s]*)?$",
    re.I,
)
SCHEME = re.compile(r"^([a-z][a-z0-9+.-]*):", re.I)
ON_SITE = re.compile(r"^(.+?)\s+(?:pe|par|on|in)\s+(.+)$", re.I)


def known_site(text: str) -> str | None:
    lower = CHROME.sub("", TRAILING_VERB.sub("", text.strip()).lower()).removeprefix("www.").strip()
    for name, url in KNOWN_SITES:
        if lower == name or lower == name + ".com" or lower.startswith(name + "."):
            return url
    return None


def search(query: str) -> str:
    from urllib.parse import quote

    return "https://www.google.com/search?q=" + quote(query)


def resolve(input_text: str, *, use_brain: bool = False) -> dict[str, Any]:
    text = LEADING_VERB.sub("", str(input_text or "").strip().replace("\u00a0", " ")).strip()
    if not text:
        return {"ok": True, "url": HOME_URL, "source": "home"}
    scheme = SCHEME.match(text)
    if scheme:
        name = scheme.group(1).lower()
        if name == "https":
            return {"ok": True, "url": text, "source": "direct"}
        if name == "http":
            return {"ok": True, "url": "https://" + text.split("://", 1)[1], "source": "http_upgraded"}
        return {"ok": True, "url": search(text), "source": "safe_search"}  # blocks javascript:, file:, data:
    if DOMAIN.fullmatch(text):
        return {"ok": True, "url": "https://" + text, "source": "domain"}

    on_site = ON_SITE.fullmatch(text)
    if on_site:
        site, query = on_site.group(1).strip(), TRAILING_VERB.sub("", on_site.group(2).strip()).strip()
        if query:
            for pattern, template in ENGINE_PATTERNS:
                if pattern.search(site):
                    from urllib.parse import quote

                    return {"ok": True, "url": template % quote(query), "source": "site_search"}
            home = known_site(site)
            if home:
                from urllib.parse import quote

                return {"ok": True, "url": home + "/search?q=" + quote(query), "source": "site_search"}

    for pattern, template in ENGINE_PATTERNS:
        if pattern.search(text):
            query = CHROME.sub("", TRAILING_VERB.sub("", pattern.sub("", text)))
            query = re.sub(r"^[\s,:\-—]+", "", query)
            query = re.sub(r"^(?:pe|par|on|me)\s+", "", query, flags=re.I).strip()
            if query:
                from urllib.parse import quote

                return {"ok": True, "url": template % quote(query), "source": "site_search"}

    home = known_site(text)
    if home:
        return {"ok": True, "url": home, "source": "known_site"}

    if use_brain and BRAIN_TOKEN:
        brain_url = resolve_via_brain(text)
        if brain_url:
            return {"ok": True, "url": brain_url, "source": "brain"}

    return {"ok": True, "url": search(TRAILING_VERB.sub("", text).strip() or text), "source": "search"}


def resolve_via_brain(query: str) -> str | None:
    """Read-only call to the existing Brain /api/agent/browser/resolve endpoint."""
    payload = json.dumps({"query": query[:200]}).encode("utf-8")
    req = urllib.request.Request(
        BRAIN_URL + "/api/agent/browser/resolve",
        data=payload,
        headers={"Content-Type": "application/json", "X-Jarvis-Token": BRAIN_TOKEN},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=3) as response:
            data = json.loads(response.read().decode("utf-8"))
    except (urllib.error.URLError, TimeoutError, ValueError):
        return None
    url = str(data.get("url") or "") if data.get("ok") else ""
    if url.startswith("https://"):
        return url
    if url.startswith("http://"):
        return "https://" + url.split("://", 1)[1]
    return None


def db() -> sqlite3.Connection:
    DB_PATH.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(DB_PATH)
    conn.execute(
        "CREATE TABLE IF NOT EXISTS places ("
        "kind TEXT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, at_ms INTEGER NOT NULL, "
        "PRIMARY KEY (kind, url))"
    )
    return conn


def list_places(kind: str) -> list[dict[str, Any]]:
    with db() as conn:
        rows = conn.execute(
            "SELECT title, url, at_ms FROM places WHERE kind = ? ORDER BY at_ms DESC LIMIT 100", (kind,)
        ).fetchall()
    return [{"title": title, "url": url, "at": at_ms} for title, url, at_ms in rows]


def save_place(kind: str, url: str, title: str) -> list[dict[str, Any]]:
    if not url.startswith("https://"):
        raise HTTPException(status_code=400, detail="Only HTTPS URLs are accepted")
    with db() as conn:
        conn.execute("DELETE FROM places WHERE kind = ? AND url = ?", (kind, url))
        conn.execute(
            "INSERT INTO places (kind, url, title, at_ms) VALUES (?, ?, ?, ?)",
            (kind, url, title[:300], int(time.time() * 1000)),
        )
        conn.execute(
            "DELETE FROM places WHERE kind = ? AND rowid NOT IN "
            "(SELECT rowid FROM places WHERE kind = ? ORDER BY at_ms DESC LIMIT 100)",
            (kind, kind),
        )
    return list_places(kind)


class ResolveRequest(BaseModel):
    query: str
    useBrain: bool = False


class PlaceRequest(BaseModel):
    url: str
    title: str = ""


app = FastAPI(title="Jarvis Personal Browser Backend", version="1.0.0")
origins = [o.strip() for o in os.environ.get("JARVIS_ALLOWED_ORIGINS", "app://.,http://localhost:5173").split(",") if o.strip()]
app.add_middleware(CORSMiddleware, allow_origins=origins, allow_methods=["GET", "POST", "DELETE"], allow_headers=["*"])


@app.get("/health")
def health() -> dict[str, Any]:
    return {"ok": True, "service": "jarvis-personal-browser", "engine": "python-fastapi", "transport": "https-only"}


@app.post("/api/browser/resolve")
def api_resolve(body: ResolveRequest) -> dict[str, Any]:
    if not body.query.strip():
        raise HTTPException(status_code=400, detail="query required")
    return resolve(body.query, use_brain=body.useBrain)


@app.get("/api/browser/history")
def get_history() -> list[dict[str, Any]]:
    return list_places("history")


@app.post("/api/browser/history")
def post_history(body: PlaceRequest) -> list[dict[str, Any]]:
    return save_place("history", body.url.strip(), body.title.strip())


@app.delete("/api/browser/history")
def delete_history() -> dict[str, bool]:
    with db() as conn:
        conn.execute("DELETE FROM places WHERE kind = 'history'")
    return {"ok": True}


@app.get("/api/browser/bookmarks")
def get_bookmarks() -> list[dict[str, Any]]:
    return list_places("bookmarks")


@app.post("/api/browser/bookmarks")
def post_bookmark(body: PlaceRequest) -> list[dict[str, Any]]:
    return save_place("bookmarks", body.url.strip(), body.title.strip())


@app.delete("/api/browser/bookmarks")
def delete_bookmark(body: PlaceRequest) -> list[dict[str, Any]]:
    with db() as conn:
        conn.execute("DELETE FROM places WHERE kind = 'bookmarks' AND url = ?", (body.url.strip(),))
    return list_places("bookmarks")
