# Pulse shipment reconciliation

Use this procedure when a shipment's delivered status is confirmed and its Pulse item must be closed manually. Match the exact tracking code, never only the carrier name, because one carrier can have several open shipments. When the shipment has no tracking code, match its exact order ID and product name instead.

## 1. Read the Pulse feed

Import the Conduit plugin as a package from its parent directory, then use its control functions rather than editing Pulse's database directly:

```python
import json
import os
import sys
from pathlib import Path

home = Path(os.environ.get("HERMES_HOME", str(Path.home() / ".hermes")))
sys.path.insert(0, str(home / "plugins"))
from conduit_push import pulse, pulse_control

store = pulse.open_store(home)
feed = pulse_control.feed(store, home, proposals=True, looks=True)
```

Search each card's complete JSON for the exact tracking code. A morning brief nests shipment text in `look.facts.open`, so inspecting only card titles misses it.

```python
matches = [
    card for card in feed["cards"]
    if tracking_code in json.dumps(card, ensure_ascii=False, default=str)
]
```

Stop and report when there is no exact match or the match is ambiguous. Do not guess a card or item ID.

Also search `pulse_control.items(store, home=home)` for the same identifier: a re-fingerprinted shipment can leave several open commitment items for one order, and some have no card or brief line. Close every exact match, not only the first.

When every exact card match is already done and the open-item search has no exact match, make no Pulse write and report the item as already reconciled. Do not manufacture a `changed` result or close a card again.

Prefer today's brief when several briefs name the same line, checking both `look.facts.open_items` and `look.facts.today_items`.

## 2. Close the matching item

For a morning brief card (`kind == "brief"`), pair each entry in `look.facts.open` with the entry at the same index in `look.facts.open_items`. Select the item ID whose text contains the exact tracking code, then close that line:

```python
changed = pulse_control.brief_line(store, brief_card["id"], item_id, "done")
```

Do not pass the brief container to `done`: that would close unrelated lines. For a follow-up or report-item card that directly represents the shipment, use:

```python
changed = pulse_control.done(store, card["id"], True)
```

For an exactly matched open item that no card or brief line names, close it as done through the store API (never `forget`, which records it as cancelled):

```python
changed = store.close_item(item_id, status="done", closed_by="user")
```

## 3. Verify before reporting

For each item just closed, require `changed is True`, then re-read the open items and card state. The already-reconciled path above needs no mutation, but still requires the absence of an exact open match:

```python
open_items = pulse_control.items(store, home=home)
updated = pulse_control.feed(store, home, proposals=True, looks=True)
```

Confirm the exact tracking code is absent from `open_items`. For a brief, also confirm its `look.facts.line_marks[str(item_id)]["what"]` is `"done"`. Report completion only after these checks pass.

Pulse's Done action has no source-link field. Preserve the official tracking URL in durable shipment state or the completion report, and never claim it was embedded in the Pulse card.
