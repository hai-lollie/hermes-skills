# Out-for-delivery alerts

A parcel that is out for delivery arrives within hours, so this one status does not wait for the ordinary outbox: it is sent as soon as a sweep reads it, once per package, without checking the carrier page first.

## What counts

- A shipping message whose own status sentence says the parcel is out for delivery, in any configured locale: `out for delivery`, `saiu para entrega`, `em rota de entrega`, `配達中`, `持ち出し中`, `en reparto`, `en cours de livraison`, `in Zustellung`, `in consegna`.
- A carrier or marketplace page that shows it during [carrier lookups](carrier-lookups.md). Record it with `:confirm-out-for-delivery`, never with a hand-made card, so both sources share one alert.
- Not evidence: progress graphics, announcements (`we will tell you when it is out for delivery`), returns to the sender, and mail older than one day. An older message stays in the ordinary outbox and needs validation like any other update.

## Send

Run this right after `:scan`, before the slower carrier lookups, and again after any `:confirm-out-for-delivery`:

```bash
clojure -X:run :command :alerts
```

It prints `[{:shipment-id … :what … :when "2026-01-02T12:32"}]`, or `[]` when there is nothing to send. `:when` is the local time computed at that moment: a few minutes ahead, or the end of `:alerts :quiet-hours` at night, because a timed Pulse card ignores Pulse's own night hours. Run the command again rather than reusing an old `:when`, which Pulse refuses once it has passed.

For each entry, in order:

1. **Pulse**, when it can deliver now:
   - `conduit_pulse_add` is available, and `hermes conduit-push pulse status` says `Pulse: on` and does not say `Follow-ups used today's … tokens; checks resume tomorrow`. With that budget spent, Pulse accepts a card but holds it until the next day.
   - Call `conduit_pulse_add` with `:what` and **always** `:when`. Without `:when`, the card comes the next morning, after the parcel.
   - Acknowledge with the returned ID:

     ```bash
     clojure -X:run :command :ack \
       :shipment-id '"tracking:AB123456789CD"' :pulse-id '"123"' :comes-at '"Saturday 02 January, 12:32"'
     ```

2. **Fallback**, when Pulse is unavailable, out of budget, or refuses or fails the call:
   - Put `:what` in the final response, which the cron job delivers to the Inbox. Never finish `[SILENT]` in a run with a fallback alert.
   - When `conduit_notify` is available, call it once with the title `Out for delivery` and the alert text, several alerts joined in one body. It words the phone notification of that same response.
   - Acknowledge with `:pulse-id '"inbox"'`, so the next sweep does not repeat it.

Use one route per package, never both. If neither route works, do not acknowledge: the next sweep tries again while the evidence is less than one day old.

## Once per package

`:ack` stores `:out-for-delivery-alerted-at` on the shipment. A second delivery round, a later email with a corrected product name, and an order that gains its tracking code do not alert again. Parcels of one order with different tracking codes are different packages, so each has its own alert. Later statuses such as a failed attempt or a delivery still go through the ordinary outbox.
