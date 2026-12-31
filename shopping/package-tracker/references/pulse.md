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

## Changing card granularity

Before proposing or implementing a digest or other batching design, inspect the current `conduit_pulse_add` schema and its implementation for text limits and whitespace normalization. Prove that the chosen card shape can carry the complete intended content before creating a branch; if it cannot, present the limitation and alternatives before writing code.

## Deliver validated pending updates

Out-for-delivery alerts are the exception to this section: send them first, unvalidated and with their own `:when`, following [out-for-delivery.md](out-for-delivery.md).

1. Deliver only entries validated during this sweep: the ones `:record-lookup` answered with `:send`. If validation is blocked, leave the entry pending and unacknowledged and record the lookup privately. Never create a failure-only card.
2. For each, call `conduit_pulse_add` with its `:what`.
3. Pass `:when` only if `:send` has it. The command leaves out a date that is not ahead, so Pulse uses its next opportunity.
4. After each successful write, acknowledge the outbox entry using the returned Pulse ID and delivery time:

   ```bash
   clojure -X:run :command :ack \
     :shipment-id '"tracking:AB123456789CD"' :news-id '"1a2b3c4d"' :pulse-id '"123"' \
     :comes-at '"Monday 14 December, 09:00"'
   ```

   Omit `:comes-at` when Pulse returns no value. Shell-quote EDN values and never interpolate reminder text into a shell command.
5. If Pulse fails, do not acknowledge. Leave the entry pending and continue with other validated entries.
6. Identical sweeps must not create duplicate Pulse cards.
7. After a successful corrected or fresher validated card, search open Pulse items for the exact order ID or tracking code. Close any superseded failure-only item as done and verify its old item ID is no longer open; never close the just-created card or an unrelated brief line. This prevents a stale failure reminder from competing with the validated update.
8. Pulse owns notification timing. Cron uses `deliver: "inbox"` for the scheduler fallback, so finish `[SILENT]` after successful Pulse writes to avoid a duplicate Inbox report. A delivery code is the exception: it always goes in the final response, per [delivery-codes.md](delivery-codes.md).

## Reconcile a confirmed delivery

When the user confirms delivery or an official courier lookup changes the status, follow [pulse-reconciliation.md](pulse-reconciliation.md). Match the exact tracking code, or the exact order ID and product name when no tracking code exists, and verify the write. Never mark a morning brief container Done when only one line is complete.

Without Conduit, record the confirmed shipment status but do not attempt Pulse reads, closures or acknowledgements.
