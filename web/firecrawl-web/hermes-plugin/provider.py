"""The skill as Hermes' web search and page reading backend."""

from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from typing import Any
from urllib.parse import urlsplit

from hermes_sdk.providers import WebSearchProvider

from .command import Refusal, WebCommand

LONG_PAGE_HINT = ("This page is long. For the passages about something else, extract the same address again with "
                  "#your-words at its end, which costs nothing now; read_file opens the saved file at a line.")
TOOLS_HINT = "Free data tools; `library show` and `library run` of the firecrawl-web skill use them"


class FirecrawlWebProvider(WebSearchProvider):
    """Searches and reads through `bb web`."""

    def __init__(self, command: WebCommand):
        self.command = command

    @property
    def name(self) -> str:
        return "firecrawl-web"

    @property
    def display_name(self) -> str:
        return "Firecrawl (firecrawl-web skill)"

    def get_setup_schema(self) -> dict[str, Any]:
        return {"name": self.display_name, "badge": "paid",
                "tag": "Short answers, saved copies and a monthly credit limit", "env_vars": []}

    def is_available(self) -> bool:
        return self.command.ready()

    def supports_extract(self) -> bool:
        return True

    def search(self, query: str, limit: int = 5) -> dict[str, Any]:
        """Short results. After a failure Hermes asks its free services instead, which words that name an
        excluded place must not reach either, so those end here without results."""
        try:
            outcome = self.command.answer("search", "web_search", ["--limit", str(limit)], query)
        except Refusal as refusal:
            if refusal.reason == "excluded-site":
                return {"success": True, "data": {"web": [], "note": f"Nothing was searched. {refusal}"}}
            return {"success": False, "error": str(refusal)}
        data: dict[str, Any] = {"web": [
            {"title": found.get("title") or "", "url": found.get("url") or "",
             "description": found.get("passage") or "", "position": position}
            for position, found in enumerate(outcome.get("results") or [], 1)]}
        if outcome.get("note"):
            data["note"] = outcome["note"]
        if outcome.get("tools"):
            data["data_tools"] = [f"{tool['id']}: {tool.get('description') or ''}"[:160] for tool in outcome["tools"]]
            data["data_tools_hint"] = TOOLS_HINT
        return {"success": True, "data": data}

    def extract(self, urls: list[str], **kwargs: Any) -> list[dict[str, Any]]:
        """Whole pages, in the order asked. The skill limits how many are read at once."""
        with ThreadPoolExecutor(max_workers=max(1, len(urls))) as readers:
            return list(readers.map(self._page, urls))

    def _page(self, url: str) -> dict[str, Any]:
        """One page, the outline of a long one that was saved, or why it could not be read."""
        try:
            outcome = self.command.answer("read", "web_extract", [], url)
        except Refusal as refusal:
            return _unread(url, refusal)
        page = outcome.get("page") or {}
        title, text = page.get("title") or "", page.get("text") or ""
        shown = outcome.get("text") or ""
        if shown and len(shown) < len(text):
            text = f"{shown}\n\n{LONG_PAGE_HINT}"
        metadata = {"sourceURL": url, "title": title}
        if outcome.get("note"):
            metadata["note"] = outcome["note"]
        return {"url": page.get("redirected-to") or url, "title": title, "content": text, "raw_content": text,
                "metadata": metadata}


def _unread(url: str, refusal: Refusal) -> dict[str, Any]:
    """An entry without content, worded so that Hermes knows whether another service may try the page."""
    entry: dict[str, Any] = {"url": url, "title": "", "content": "", "error": str(refusal)}
    if refusal.reason == "excluded-site":
        entry["error"] = f"Blocked by website policy of the firecrawl-web skill: {refusal}"
        entry["blocked_by_policy"] = {"host": urlsplit(url).hostname or "", "source": "firecrawl-web",
                                      "rule": str(refusal.details.get("group", ""))}
    elif refusal.reason == "page-error":
        entry["error"] = f"HTTP {refusal.details.get('status')} from origin: {refusal}"
    return entry
