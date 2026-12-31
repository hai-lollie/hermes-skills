# Default scheduler chat adapter

Use this guide when Conduit is absent, Pulse is off, or no Pulse effect was injected. This is the default notification path and needs no plugin beyond Hermes cron.

## Deliver through the regular scheduler chat

1. Cron jobs use `deliver: "inbox"`, so their response becomes an Inbox message. `failure_deliver` stays `"inbox"`. Use `"origin"` instead only when the user prefers the chat the job was created from.
2. Send delivery codes first, following [delivery-codes.md](delivery-codes.md), then out-for-delivery alerts, following [out-for-delivery.md](out-for-delivery.md). They need no validation, and acknowledging them settles them.
3. Validate every remaining pending entry through the online lookup procedure before delivery. An entry is validated when `:record-lookup` answered it with `:send` in this sweep; news read on a page is in the outbox too. If any entry remains unvalidated, do not run `:deliver`: the current plugin publishes and acknowledges the whole outbox, so it would leak unvalidated entries. Leave every entry pending and unacknowledged, and report how many validated entries are held back plus the blocking lookup reasons. Never finish `[SILENT]` while validated updates are waiting; this all-or-nothing fallback must not silently strand them.
4. When every remaining entry is validated, run the default delivery command:

   ```bash
   clojure -X:run :command :deliver
   ```

5. With no injected `:pulse-add!`, `main!` selects `SchedulerChatPlugin`. The plugin prints each reminder as ordinary chat text and acknowledges it in the outbox after publication.
6. Return the printed reminder text as the cron response, not the machine-readable summary. When nothing was pending, no delivery code was due and no out-for-delivery alert used the fallback, finish `[SILENT]`. A quiet sweep still returns printed reminders: only the routine counts are dropped.
7. If printing or cron delivery fails, report the failure. Do not create a duplicate Pulse card as a fallback.

Interactive `/package-tracker` runs use the same plugin and print reminders directly into the current chat.

To use another destination programmatically, implement `DeliveryPlugin` and pass it to `main!` as `:delivery-plugin`.
