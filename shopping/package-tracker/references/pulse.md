# Optional Conduit Pulse adapter

Load this guide only when the Conduit plugin is present and `conduit_pulse_add` is available. The mail sweep, pure logic and durable outbox do not otherwise depend on Pulse.

## Availability

- The Conduit plugin supplies `conduit_pulse_add` and the Pulse control functions.
- `hermes conduit-push pulse status` should report `Pulse: on` and a configured home chat.
- If the tool is unavailable or Pulse is off, use [scheduler-chat.md](scheduler-chat.md). Do not leave reminders stranded or acknowledge an unsuccessful Pulse write.

## Card content

- `:what` includes the extracted product name before the status when the message identifies one. Long names are shortened so the order, exception and tracking code remain visible.
- Damaged returns, returns to sender, recipient-unavailable attempts and delays use specific labels instead of a generic delivery exception. A damaged or returned parcel does not keep a stale estimated-delivery `:when`.
- Product names and precise statuses participate in the shipment fingerprint. The first scan after upgrading can therefore create one refreshed card for an affected existing shipment, while later identical sweeps remain deduplicated.

## Deliver pending updates

1. For each `:pending` entry, call `conduit_pulse_add` with `:what`.
2. Include `:when` for a future estimated delivery. Omit it when the ETA is before today, so Pulse uses its next opportunity instead of a past date.
3. After each successful write, acknowledge the outbox entry using the returned Pulse ID and delivery time:

   ```bash
   clojure -X:run :command :ack \
     :shipment-id '"tracking:AB123456789CD"' :pulse-id '"123"' \
     :comes-at '"Monday 14 December, 09:00"'
   ```

   Omit `:comes-at` when Pulse returns no value. Shell-quote EDN values and never interpolate reminder text into a shell command.
4. If Pulse fails, do not acknowledge. Leave the entry pending and continue with other entries.
5. Identical sweeps must not create duplicate Pulse cards.
6. Pulse owns notification timing. Cron uses `deliver: "origin"` for the scheduler fallback, so finish `[SILENT]` after successful Pulse writes to avoid a duplicate regular-chat report.

## Reconcile a confirmed delivery

When the user confirms delivery or an official courier lookup changes the status, follow [pulse-reconciliation.md](pulse-reconciliation.md). Match the exact tracking code, or the exact order ID and product name when no tracking code exists, and verify the write. Never mark a morning brief container Done when only one line is complete.

Without Conduit, record the confirmed shipment status but do not attempt Pulse reads, closures or acknowledgements.
