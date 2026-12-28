# Online carrier lookups in every sweep

Every sweep tries to check each open shipment on the carrier's own tracking page, because shipping mail often stops before the parcel arrives. Mail extraction stays the source of shipment records; the carrier check adds fresher status. Even when a check fails, the attempt and its reason are recorded.

This procedure is agent-driven: the Clojure CLI has no lookup command yet, so the sweep reads state with file tools and keeps its own lookup log.

## 1. Select open shipments

Read the `state-file` from `config.edn` (default `${HERMES_HOME}/package-tracker/tracking.edn`) with a file-reading tool. Do not print it. A shipment is open when either:

- it has a current pending entry requiring official or user-confirmed validation, regardless of status or age, so blocked work cannot age out; or
- it has no pending entry, its status is not `:delivered`, `:return-to-sender` or `:damaged-return`, and its `:sent-at` is within the `:mail :lookback-days` window or its `:status-source` is `:official-marketplace`. That page can be the parcel's only source of updates, so age alone never closes it.

Shipments without a tracking code still count: an order ID plus an official link from the mail can be enough.

## 2. Find the tracking page

Try these sources in order and stop at the first page that answers:

1. **Cached link.** The lookup log's `tracking_url` from an earlier sweep.
2. **Link in the shipping mail.** Re-read the source message named by the shipment's `:source` through email-reader, read-only, and take the tracking link it gives. Decode HTML entities (`&#x3D;`, `&amp;`). Cache the URL in the lookup log, because normalized mail is deleted after `:scan`.
3. **Known carrier templates.** The carrier rules in SKILL.md's "Courier status lookups".
4. **Web search.** Search for the carrier name plus `rastreamento` or `tracking`, and use only the carrier's own domain or the domain its mail links to.

A Shop app interstitial is not parcel evidence. A `shop.com` or `open.shop.app` page containing only **Download Shop**, a QR code, app-store badges or generic marketing is `no events`, even when reached from a merchant's tracking button. Do not cache that interstitial as `tracking_url`; continue to the next source and use the exact tracking code with the official carrier. Only an order-specific Shop page with the exact order or parcel identity and actual events can count as a marketplace result.

Third-party aggregators are allowed only under the rules in SKILL.md (for example Ship24 for Correios). Cite them as the retrieval source.

## 3. Read the page

- Use `web_extract` first. When the page needs JavaScript (a spinner, an empty table or "Loading"), open it in the browser and wait for the events to render.
- For a marketplace page that requires an account, use the local browser's saved vault login rather than treating the login redirect as parcel evidence. Amazon can split identifier, password and one-time code across separate screens: fill each screen through `browser_vault` and never type or expose the secrets. Return to the exact order URL after the redirect, and exclude addresses and payment details from extracted snippets.
- If an unattended run blocks `browser_exec`, leave affected pending entries unacknowledged and report that validation is blocked. `hermes config set approvals.cron_mode approve` auto-approves flagged actions throughout cron, not only the browser: explain that broader effect and apply it only after the user explicitly approves the cron-wide security change, then verify with `hermes config get approvals.cron_mode`. Browser-only authorization is not enough. The setting persists until reverted, so keep it only when the user approved that persistent cron-wide scope. Reuse the resulting signed-in browser profile on later sweeps.
- A marketplace order can hold several shipments. Before confirming or closing anything by order ID, open the order-details page and read every shipment's status and tracking link: mail merged at order level can label one parcel with a sibling's product name, and a sibling can be damaged or returned while the tracked parcel is delivered. When the tracked shipment has a code, confirm delivery only for that exact code. Without one, confirm by order ID only when the page shows every shipment in the order delivered. An `<order>/<parcel>` key names one parcel, so that parcel's own page is enough to confirm it.
- Before reading a tracking page, validate the page identity in the same JavaScript evaluation that extracts the status: require the expected HTTPS origin and, for URL formats that carry it, an exact match of the order ID or tracking code in the decoded path or query, not a substring of `location.href`. Reject the read when a check fails, and for a redirected or form-based result page whose URL omits the identifier require the expected origin plus the exact on-page shipment identity instead. Another cron job can drive the same local browser at the same time, so a read can land on its tab: never navigate or close a tab this sweep did not open.
- Read the status from the page's own status elements, not from the whole page text: that also keeps the delivery address out of the snippet. Selectors change, so when one finds nothing, look at the page again instead of reporting `no events`. For example, Amazon's `/progress-tracker/package` page uses `.pt-promise-main-slot` (expected date), `.pt-status-main-status`, `.pt-status-secondary-status`, `.pt-delivery-card-trackingId` and `#tracking-events-container` (carrier events).
- Close the tabs this sweep opened by their own target IDs, as the last action of a browser call. Closing one before the next `new_tab` in the same call can fail that navigation with `tab-closed`.
- Never bypass a captcha, Cloudflare Turnstile, login or rate limit. Record it as a failed check. A normal saved-login sign-in is not a bypass. A browser-verification page that doesn't move on by itself within a short wait is `blocked`.
- Extract only what the page states: the latest event, its date and time as displayed, and any expected delivery date. Map events to tracker statuses with the same rules as mail. A failed attempt is never delivered, and a return to sender is never in transit.

## 4. Record the result

Keep the lookup log at `${HERMES_HOME}/package-tracker/lookups.json`, private (`0600`) and outside the skill. Write it with a file tool. One entry per shipment ID:

```json
{
  "tracking:AB123456789CD": {
    "carrier": "Example Express",
    "tracking_url": "https://carrier.example/track?code=AB123456789CD",
    "checked_at": "2026-01-02T13:00:00Z",
    "result": "found",
    "status": "out-for-delivery",
    "event_at": "02/01/2026 09:14",
    "eta": "2026-01-02",
    "reason": null,
    "reported": {"result": "found", "status": "out-for-delivery", "eta": "2026-01-02"}
  }
}
```

- `result` is `found` when the carrier page returned events for this shipment, otherwise `failed` with a short `reason`: `no tracking link`, `captcha`, `blocked`, `page error`, `browser unavailable`, or `no events`.
- A failed check never changes the shipment's status.
- When the carrier page shows the parcel out for delivery now, run `:confirm-out-for-delivery` with the shipment ID, then send what `:alerts` prints, per [out-for-delivery.md](out-for-delivery.md). It alerts only when that package was never alerted. Set the entry's `reported` after the alert is sent, and do not send the generic notification in section 5 for this status. The one exception is a package alerted earlier whose carrier `eta` now differs from `reported`: send only that new date as in section 5, then update `reported`.
- When the carrier page shows delivery, run `:confirm-delivery` (see [command.md](../command.md)) so mail sweeps stop reminding. That command labels the source `:user-confirmed`, so keep the carrier `tracking_url` and `checked_at` in the lookup log as the real provenance, and follow the "Reconcile a confirmed delivery" section of SKILL.md.

## 5. Tell the user only what changed

Out-for-delivery results follow section 4 instead. For every other status, compare a `found` result with the entry's `reported` value and notify only when `status` or `eta` differs. Identical checks and failed lookups stay silent, even four times a day.

- **Found, new status:** `<Merchant> order <id>: <status> (carrier site). Expected delivery: <date>.`
- **Failed:** Record the reason privately and include it in the sweep's lookup-failure counts. Never create a failure-only Pulse card or scheduler-chat reminder.

Send found notifications through the same adapter as the sweep: Pulse per [pulse.md](pulse.md) (include `when` only for a future date), otherwise a line in the scheduler-chat response per [scheduler-chat.md](scheduler-chat.md). Update `reported` only after the write succeeds. After a corrected pending entry is delivered, also set its lookup entry's `reported` to the corrected `result`, `status` and `eta`, so the same update is not notified again. Never print tracking pages, addresses or recipient names.

The sweep report includes lookup counts: checked, found, failed and notified.
