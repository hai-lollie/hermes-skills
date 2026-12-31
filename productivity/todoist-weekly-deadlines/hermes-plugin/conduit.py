"""Putting the week on Conduit's Pulse screen. Conduit has no command for a drawn card, so its own code writes it."""

from __future__ import annotations

import fcntl
import importlib
import sys
from pathlib import Path
from types import ModuleType
from typing import Any, Mapping

from .week import Refusal

CONDUIT = "hermes_plugins.conduit_push"


def put_on_pulse(card: dict[str, Any], home: Path, data_dir: Path, now: float,
                 modules: Mapping[str, ModuleType] = sys.modules) -> dict[str, Any]:
    """Put the card on the Pulse screen, or raise why Pulse cannot take it. Conduit's modules are no interface: any
    surprise in them ends here, told by its kind."""
    conduit = next((module.__name__ for name, module in list(modules.items())
                    if name == CONDUIT or name.startswith(CONDUIT + "__home_")), None)
    if conduit is None:
        raise Refusal("no-conduit", "the Conduit plugin is not loaded in Hermes")
    try:
        return _on_pulse(conduit, card, Path(home), Path(data_dir), now)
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
