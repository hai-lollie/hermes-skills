# Default scheduler chat adapter

Use this guide when Conduit is absent, Pulse is off, or no Pulse effect was injected. This is the default notification path and needs no plugin beyond Hermes cron.

## Deliver through the regular scheduler chat

1. Cron jobs use `deliver: "origin"` so their response reaches the regular chat. `failure_deliver` may remain `"inbox"`.
2. Validate every pending entry through the online lookup procedure before delivery. If any entry remains unvalidated, do not run `:deliver`: the current plugin publishes and acknowledges the whole outbox, so it would leak unvalidated entries. Leave every entry pending and unacknowledged, and report how many validated entries are held back plus the blocking lookup reasons. Never finish `[SILENT]` while validated updates are waiting; this all-or-nothing fallback must not silently strand them.
3. When every pending entry is validated, run the default delivery command:

   ```bash
   clojure -X:run :command :deliver
   ```

4. With no injected `:pulse-add!`, `main!` selects `SchedulerChatPlugin`. The plugin prints each reminder as ordinary chat text and acknowledges it in the outbox after publication.
5. Return the printed reminder text as the cron response, not the machine-readable summary. When nothing was pending, finish `[SILENT]`.
6. If printing or cron delivery fails, report the failure. Do not create a duplicate Pulse card as a fallback.

Interactive `/package-tracker` runs use the same plugin and print reminders directly into the current chat.

To use another destination programmatically, implement `DeliveryPlugin` and pass it to `main!` as `:delivery-plugin`.
