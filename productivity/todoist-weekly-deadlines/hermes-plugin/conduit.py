"""Delivering the week through Conduit: its Pulse screen, or else its Inbox. Conduit has no command for a drawn card,
so its own code writes it."""

from __future__ import annotations

import fcntl
import importlib
import json
import sys
from pathlib import Path
from types import ModuleType
from typing import Any, Callable, Mapping

from .week import Refusal

CONDUIT = "hermes_plugins.conduit_push"


def deliver(card: dict[str, Any], report: dict[str, Any], home: Path, data_dir: Path, now: float,
            modules: Mapping[str, ModuleType] = sys.modules) -> dict[str, Any]:
    """Put the card on Pulse, or the report in the Inbox when Pulse cannot take it. The caller has no say in it."""
    problems: list[str] = []
    for place, put in (("pulse", lambda conduit: _on_pulse(conduit, card, Path(home), Path(data_dir), now)),
                       ("inbox", lambda conduit: _in_inbox(conduit, report, Path(home)))):
        try:
            return {"delivered": place, **_with_conduit(modules, put), "problems": problems}
        except Refusal as refusal:
            problems.append(f"{place}: {refusal}")
    return {"delivered": "nowhere", "problems": problems}


def _with_conduit(modules: Mapping[str, ModuleType], put: Callable[[str], dict[str, Any]]) -> dict[str, Any]:
    """Use Conduit's modules. They are no interface: any surprise in them ends here, told by its kind."""
    conduit = next((module.__name__ for name, module in list(modules.items())
                    if name == CONDUIT or name.startswith(CONDUIT + "__home_")), None)
    if conduit is None:
        raise Refusal("no-conduit", "the Conduit plugin is not loaded in Hermes")
    try:
        return put(conduit)
    except Refusal:
        raise
    except Exception as failure:
        kind = type(failure).__name__
        raise Refusal("conduit-changed", f"Conduit's code did not work as expected ({kind})") from None


def _on_pulse(conduit: str, card: dict[str, Any], home: Path, data_dir: Path, now: float) -> dict[str, Any]:
    """Refresh the open card about the same subject, or add it, one delivery at a time."""
    picks = importlib.import_module(f"{conduit}.pulse_picks")
    stores = importlib.import_module(f"{conduit}.pulse_store")
    if not (home / stores.DB_NAME).is_file():
        raise Refusal("pulse-off", "Pulse was never turned on")
    store = stores.open_store(home)
    if not store.get("enabled"):
        raise Refusal("pulse-off", "Pulse is off")
    shown = {**_drawn(picks, card, home), "level": "screen", "moment": ""}
    data_dir.mkdir(parents=True, exist_ok=True)
    with open(data_dir / "card.lock", "w", encoding="utf-8") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        return _written(stores, store, shown, card["entry"]["subject"], now)


def _drawn(picks: Any, card: dict[str, Any], home: Path) -> dict[str, Any]:
    """What Conduit makes of the card, as long as it keeps the whole table."""
    entry = card["entry"]
    pick, problem = picks.parse(entry, drawn_types=picks.drawn_types(home))
    kept = ((pick or {}).get("facts") or {}).get("body") or {}
    if len((kept.get("table") or {}).get("rows") or []) != len(entry["facts"]["body"]["table"]["rows"]):
        raise Refusal("cannot-draw", f"Conduit cannot draw this card ({problem or 'rows are missing'}); "
                                     "is the app up to date?")
    return {"title": card["title"], "why": card["why"], "news": picks.news(pick), "look": picks.dumps(pick)}


def _written(stores: Any, store: Any, shown: dict[str, Any], subject: str, now: float) -> dict[str, Any]:
    """Write the card and read it back. One the user put off keeps its rest; a second open one is closed."""
    cards = store.open_cards_with([subject], 0.0)
    for index, found in enumerate(cards):
        rests = (found.get("rest_until") or 0) > now
        if store.retell_card(found["id"], shown, now, out=not rests):
            store.add_cards([], closes=[card["id"] for card in cards[index + 1:]], now=now)
            put_off = {"put_off_until": found["rest_until"]} if rests else {}
            return {**_read_back(store, found["id"], shown, subject), "refreshed": True, **put_off}
    card_id = store.add_card({**shown, "kind": stores.NOTICED, "topic": "other", "subject": subject, "created_at": now})
    return {**_read_back(store, card_id, shown, subject), "refreshed": False}


def _read_back(store: Any, card_id: int, shown: dict[str, Any], subject: str) -> dict[str, Any]:
    """The card's number, once Pulse holds it as the one open card about its subject, as written."""
    held = store.open_cards_with([subject], 0.0)
    if [card["id"] for card in held] != [card_id] or any(held[0].get(key) != value for key, value in shown.items()):
        raise Refusal("not-saved", "Pulse does not hold the card as it was written")
    return {"card_id": card_id}


def _in_inbox(conduit: str, report: dict[str, Any], home: Path) -> dict[str, Any]:
    """File the text in the configured feed. Conduit itself checks that the user lets Hermes file there."""
    feeds = importlib.import_module(f"{conduit}.feed_store")
    store = feeds.FeedStore(home)
    found = [feed["id"] for feed in store.feeds() if feed["name"] == report["feed"]]
    if len(found) != 1:
        raise Refusal("no-feed", f"Conduit's Inbox has {len(found) or 'no'} feeds named {report['feed']}")
    try:
        checked = feeds.parse_report(json.dumps({key: report[key] for key in ("title", "body", "id")}).encode())
        filed = store.post(found[0], checked, by_hermes=True)
        held = store.report(filed["id"])
    except feeds.FeedError as failure:
        raise Refusal("feed-refused", str(failure)) from None
    if any(held[key] != checked[key] for key in ("title", "body")):
        raise Refusal("not-saved", "the Inbox does not hold the report as it was written")
    return {"report_id": filed["id"], "already_there": filed["duplicate"]}
