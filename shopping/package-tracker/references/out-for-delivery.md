# Out-for-delivery alerts

A parcel that is out for delivery arrives within hours, so this one status does not wait for the ordinary outbox: Pulse gets it as soon as a sweep reads it, once per package, without checking the carrier page first. The fallback below goes out with the run's final response. A parcel whose delivery code is due with `:occasion :delivery-day` is told through [delivery-codes.md](delivery-codes.md) instead, and `:alerts` leaves it out.

## What counts

- A shipping message whose own status sentence says the parcel is out for delivery, in any configured locale: `out for delivery`, `saiu para entrega`, `em rota de entrega`, `配達中`, `持ち出し中`, `en reparto`, `en cours de livraison`, `in Zustellung`, `in consegna`.
- A carrier or marketplace page that shows it during [carrier lookups](carrier-lookups.md). Record it with `:record-lookup`, never with a hand-made card, so both sources share one alert. `:confirm-out-for-delivery` is for news without a page.
- Not evidence: progress graphics, announcements (`we will tell you when it is out for delivery`), returns to the sender, and mail older than one day. An older message stays in the ordinary outbox and needs validation like any other update.

## Send

Run this right after `:scan`, before the slower carrier lookups, and again whenever `:record-lookup` answers `:next :alerts`:

```bash
clojure -X:run :command :alerts
```

It prints `[{:shipment-id … :what … :when "2026-01-02T12:32" :news-id "1a2b3c4d"}]`, or `[]` when there is nothing to send. `:when` is the local time computed at that moment: a few minutes ahead, or the end of `:alerts :quiet-hours` at night, because a timed Pulse card ignores Pulse's own night hours. Run the command again rather than reusing an old `:when`, which Pulse refuses once it has passed.

For each entry, in order:

1. **Pulse**, when it can deliver now:
   - `conduit_pulse_add` is available, and `hermes conduit-push pulse status` says `Pulse: on` and does not say `Follow-ups used today's … tokens; checks resume tomorrow`. With that budget spent, Pulse accepts a card but holds it until the next day.
   - Call `conduit_pulse_add` with `:what` and **always** `:when`. Without `:when`, the card comes the next morning, after the parcel. If it answers that the time has passed, run `:alerts` once more and retry with the new `:when` before using the fallback.
   - First check the open Pulse items for one that contains `Out for delivery`, the exact tracking code or order ID, as in [pulse-reconciliation.md](pulse-reconciliation.md), and the same `Estimated delivery` date as `:what`, or no date when `:what` has none. A sweep that died between sending and acknowledging leaves one: acknowledge the alert with its ID and send nothing. An item with another date is the alert of an earlier day, so send the new one. When the shipment has neither a code nor an order ID (its ID starts with `message:`), compare the whole `:what` text instead: acknowledge only when exactly one open item has the same text, otherwise send the alert.
   - Acknowledge with the returned ID:

     ```bash
     clojure -X:run :command :ack \
       :shipment-id '"tracking:AB123456789CD"' :news-id '"1a2b3c4d"' :pulse-id '"123"' \
       :comes-at '"Saturday 02 January, 12:32"'
     ```

2. **Fallback**, when Pulse is unavailable, out of budget, or refuses or fails the call:
   - Put `:what` in the final response, which the cron job delivers to the Inbox. Never finish `[SILENT]` in a run with a fallback alert.
   - When `conduit_notify` is available, the alert goes into the run's one phone notification. After the carrier lookups, run `:alerts` once more and use only what it prints, in the final response too: a parcel that arrived meanwhile or got a delivery code is gone from it, and `:when` fits the present moment. Then call the tool once, with the title `Out for delivery` and all alerts joined in one body. When a delivery code is due as well, add the alerts to that notification instead ([delivery-codes.md](delivery-codes.md), step 3): a second call would replace the first. When `:when` is the end of quiet hours, pass `quiet: true`: the Inbox message is there at once and the phone stays silent.
   - Acknowledge with the printed `:news-id` and `:pulse-id '"inbox"'` after the carrier lookups and before the ordinary delivery step. A run that dies during the lookups then leaves the alert for the next sweep, and `:deliver` cannot send it a second time. Until then, `:alerts` prints it again: skip entries already queued for the final response.

Use one route per package, never both. If neither route works, do not acknowledge: the next sweep tries again while the evidence is less than one day old.

## Once per package

`:ack` stores `:out-for-delivery-alerted-at` on the shipment. A second delivery round, a later email with a corrected product name, and an order that gains its tracking code do not alert again. The one exception is a tracking page that names another day than the alert did. Parcels of one order with different tracking codes are different packages, so each has its own alert. Later statuses such as a failed attempt or a delivery still go through the ordinary outbox.

Known limits:

- The fallback is acknowledged before Hermes delivers the final response, because the run cannot see that delivery. If it then fails, the alert is not repeated; check the job's `last_delivery_error`. Leaving it unacknowledged would instead repeat it in every sweep for a day.
- A shop message with only an order ID and a courier message with only a tracking code cannot be joined, so that parcel can alert twice. When both alerts appear in one run and clearly name the same purchase, send one and acknowledge both.
- Two packages of one order whose mail never gives a tracking code look like one package, so only the first alerts.
