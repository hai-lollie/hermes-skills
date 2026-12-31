# Delivery codes

Some shops give the buyer a code that the courier asks for at the door. Without it the parcel goes back, so the code is sent as its own message in the final response of the run that finds it. No page has to confirm it first.

## What counts

- Digits hold until the end of the local day they were mailed or read, whatever the parcel's status. Amazon Brazil mails six on the delivery day (`Sua senha de recebimento é ...`). A page that still shows them the next day renews them.
- A word holds until the delivery. Mercado Livre gives one (`Palavra-chave`), often at the purchase: sometimes in a mail, sometimes only on the order page. Read every open parcel's page in each sweep, also when no mail came.
- Other shops and languages have no rule yet. Add one to the locale's `:delivery-code-patterns` from a real mail, never from a guess, with the look-alikes it must refuse.
- Not a delivery code: a sign-in code, a card's security code, a tracking code, an order ID.

A mail's code is kept only when the mail names one tracked parcel, by its order ID or by the order link in `:order-link-patterns`. Links to two parcels, or an order with several tracking codes, leave it open which one is meant, so the code is dropped and the parcel's page is the way to get it.

## Read it on a page

When an order or tracking page shows a code for this parcel, pass it with the status, as quoted text:

```bash
clojure -X:run :command :record-lookup :shipment-id '"order:example market:1001/A"' \
  :result :found :status :in-transit :delivery-code '"EXAMPLE"'
```

Leave `:delivery-code` out when the page shows none: that keeps a code known from elsewhere. Never put a code in `:note`, `:product` or any other field.

## Send

Run this right after `:scan`, before `:alerts`, and again whenever `:record-lookup` answers `:next :codes`:

```bash
clojure -X:run :command :codes
```

It prints `[{:shipment-id … :occasion :found :what "Delivery code EXAMPLE. …" :code-id "1a2b3c4d" :quiet? false}]`, or `[]`. `:occasion` is `:found` for a code known before the delivery day and `:delivery-day` once the parcel is out. A code known early is therefore sent twice, once on each occasion. Digits of one order that came on one day are sent together (`012345 or 543210`), because each may open another package. A newer word replaces the older one.

1. Queue every `:what` for the final response, exactly as printed. The cron job delivers it to the Inbox. `:codes` prints a code until it is acknowledged, so skip one already queued under the same `:code-id`, and replace a queued text when its parcel's `:code-id` changed. Never finish `[SILENT]` in a run with a code, not even after successful Pulse writes.
2. After the page checks and before the ordinary delivery step (`:deliver` or Pulse), run `:codes` once more, so texts and `:quiet?` fit the present moment, and acknowledge each queued code:

   ```bash
   clojure -X:run :command :ack-code :shipment-id '"order:example market:1001/A"' :code-id '"1a2b3c4d"'
   ```

   - `:code-changed`: another code, text or day is due by now. Run `:codes` again, and queue and acknowledge what it prints instead.
   - `:nothing-pending`: the code expired or the parcel arrived meanwhile. Take its text out of the final response.

   A `:delivery-day` message also answers that parcel's out-for-delivery alert, which `:alerts` then leaves out and `:ack-code` settles. Without this order, `:deliver` would send that alert a second time.
3. When `conduit_notify` is available, call it once, with the title `Delivery code` and the `:what` text as the body. A run has one notification, and a second call replaces the first, so join several codes, and any fallback out-for-delivery alerts after them, in that one body. When the whole body does not fit in its 300 characters, name the codes and shops only, and if even that is too long, say how many codes wait in the Inbox, where the final response keeps every full text. Pass `quiet: true` when `:quiet?` is true.
4. The phone shows this text only when Conduit's **Settings > Notifications > Show in notifications** is on **Full previews**. With Chat names (Conduit's default) or Generic, the push arrives without the code and `conduit_notify` still answers `ok`. Hermes can neither read nor change that setting, so ask the user to set it once, then prove it with an invented code sent by a one-time job.
5. Do not use Pulse for a code: it words its messages itself, can hide them on the lock screen and holds them at night.

## Privacy

The final response, the notification and the private state file are the only places for a code. The mail that `:fetch` stages holds it too, in owner-only files that `:scan` deletes. Keep it out of routine counts, lookup notes, memory and any other message. The commands print it only in `:codes`, and forget it once the parcel is delivered or returned: at once when a page shows that, otherwise at the next scan.

The notification can show the code on the lock screen, and Full previews shows the text of Conduit's other notifications there too. When the user prefers otherwise, name only the shop in the notification and leave the code to the Inbox.

## Known limits

- Codes are found when a sweep runs. A courier who comes between two sweeps can be earlier than the message.
- A mail that names several orders in its text is read as being about the first one. An order link in the mail decides before the text.
- The code is acknowledged before Hermes delivers the final response. If that delivery fails, the code is not repeated: check the job's `last_delivery_error`.
