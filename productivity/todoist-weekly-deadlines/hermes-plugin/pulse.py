"""Keeping one card on Conduit's Pulse screen. Conduit has no command for a drawn card, so its own code writes it."""

from __future__ import annotations

import importlib
import json
import sys
from pathlib import Path
from types import ModuleType
from typing import Any, Mapping

from .week import Refusal

CONDUIT = "hermes_plugins.conduit_push"


def save(card: dict[str, Any], home: Path, now: float,
         modules: Mapping[str, ModuleType] = sys.modules) -> dict[str, Any]:
    """Refresh the open card about the same subject, or add it, and read it back."""
    conduit = next((module for name, module in list(modules.items())
                    if name == CONDUIT or name.startswith(CONDUIT + "__home_")), None)
    if conduit is None:
        raise Refusal("no-conduit", "the Conduit plugin is not loaded in Hermes")
    try:
        picks = importlib.import_module(f"{conduit.__name__}.pulse_picks")
        stores = importlib.import_module(f"{conduit.__name__}.pulse_store")
        return _saved(card, Path(home), now, picks, stores)
    except Refusal:
        raise
    except Exception as failure:  # Conduit's insides are not an interface: any surprise ends here, told by its kind.
        raise Refusal("conduit-changed",
                      f"Conduit's Pulse code did not work as expected ({type(failure).__name__})") from None


def _saved(card: dict[str, Any], home: Path, now: float, picks: Any, stores: Any) -> dict[str, Any]:
    """Write the card through Conduit's own checks."""
    if not (home / stores.DB_NAME).is_file():
        raise Refusal("pulse-off", "Pulse was never turned on")
    store = stores.open_store(home)
    if not store.get("enabled"):
        raise Refusal("pulse-off", "Pulse is off")
    entry = card["entry"]
    pick, problem = picks.parse(entry, drawn_types=picks.drawn_types(home))
    if pick is None or problem or pick["shape"] != entry["shape"]:
        raise Refusal("cannot-draw", f"Conduit cannot draw this card ({problem or 'unknown'}); is the app up to date?")
    shown = {"title": card["title"], "why": card["why"], "news": picks.news(pick), "look": picks.dumps(pick)}
    for found in store.open_cards_with([entry["subject"]], 0.0):
        if store.retell_card(found["id"], shown, now, out=True):
            return _read_back(store, found["id"], shown, updated=True)
    card_id = store.add_card({**shown, "kind": stores.NOTICED, "level": "screen", "topic": "other",
                              "subject": entry["subject"], "created_at": now})
    return _read_back(store, card_id, shown, updated=False)


def _read_back(store: Any, card_id: int, shown: dict[str, Any], updated: bool) -> dict[str, Any]:
    """The card's number, once Conduit gives back what was written."""
    kept = store.card(card_id) or {}
    if json.loads(kept.get("look") or "null") != json.loads(shown["look"]):
        raise Refusal("not-saved", "Pulse does not hold the card that was written")
    return {"card_id": card_id, "updated": updated}
