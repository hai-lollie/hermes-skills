# Online carrier lookups in every sweep

Every sweep tries to check each open shipment on the carrier's own tracking page, because shipping mail often stops before the parcel arrives. Mail extraction stays the source of shipment records; the carrier check adds fresher status. Even when a check fails, the attempt and its reason are recorded.

The agent finds and reads the pages. The commands decide which shipments are open, keep the lookup log, and answer what is news.

## 1. List the open shipments

```bash
clojure -X:run :command :open-shipments
```

Check every shipment it prints. It lists each one with a waiting reminder (`:waiting? true`), whatever its status or age, and each unfinished one that was mailed within `:mail :lookback-days` or belongs to a shop in `:no-mail-merchants`. Such a shop's page is the only source of updates, so age never closes its parcels.

Shipments without a tracking code still count: an order ID plus an official link from the mail can be enough. `:note` says how to read that parcel's page.

## 2. Find the tracking page

Try these sources in order and stop at the first page that answers:

1. **Cached link.** The printed `:tracking-url`, from an earlier sweep or the order page.
2. **Link in the shipping mail.** Re-read the message named by the printed `:source` and `:mailbox` through email-reader, read-only, and take the tracking link it gives. Decode HTML entities (`&#x3D;`, `&amp;`). Pass it as `:page` to `:record-lookup`, which keeps it for the next sweep.
3. **Known carrier templates.** The carrier rules in SKILL.md's "Courier status lookups".
4. **Web search.** Search for the carrier name plus `rastreamento` or `tracking`, and use only the carrier's own domain or the domain its mail links to.

A Shop app interstitial is not parcel evidence. A `shop.com` or `open.shop.app` page containing only **Download Shop**, a QR code, app-store badges or generic marketing is `no events`, even when reached from a merchant's tracking button. Do not pass that interstitial as `:page`; continue to the next source and use the exact tracking code with the official carrier. Only an order-specific Shop page with the exact order or parcel identity and actual events can count as a marketplace result.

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

Log every check, found or not:

```bash
clojure -X:run :command :record-lookup :shipment-id '"tracking:AB123456789CD"' \
  :result :found :status :in-transit :eta '"2027-01-08"' :event-at '"02/01/2027 09:14"' \
  :carrier '"Example Express"' :page '"https://carrier.example/track?code=AB123456789CD"'
clojure -X:run :command :record-lookup :shipment-id '"tracking:AB123456789CD"' :result :failed :reason :blocked
```

- `:found` means the page returned events for this shipment. Give the status those events state, and `:eta`, `:event-at` and `:carrier` only when the page shows them.
- `:failed` needs a `:reason`: `:no-tracking-link`, `:captcha`, `:blocked`, `:page-error`, `:browser-unavailable` or `:no-events`. It never changes the last known status or a saved link.
- Values that cannot be right are refused by field, and nothing is saved.

## 5. Do what the answer says

The command answers `{:shipment-id … :result … :status … :notify? … :what … :when … :next …}`. It has already compared the page with what the user last heard, so never compare by hand.

**`:notify? true`**: send `:what` exactly as printed, with `:when` if present, through the same adapter as the sweep: Pulse per [pulse.md](pulse.md), otherwise a line in the scheduler-chat response per [scheduler-chat.md](scheduler-chat.md). After the write succeeds, run:

```bash
clojure -X:run :command :ack-lookup :shipment-id '"tracking:AB123456789CD"' :pulse-id '"123"'
```

Leave out `:pulse-id` for the scheduler chat. Without this acknowledgement the next sweep reports the same news again, which is right when the write failed.

**`:notify? false`**: send nothing about this lookup. Never create a card or chat line only because a check failed.

**`:next`** names the step the result still needs:

| `:next` | Do this |
|---|---|
| `:confirm-delivery` | Run it (after sending the news) once the page identity rules above hold, then follow "Reconcile a confirmed delivery" in SKILL.md. It labels the source `:user-confirmed`; the lookup log keeps the page and the time as the real provenance. |
| `:confirm-out-for-delivery` | Run it, then send what `:alerts` prints, per [out-for-delivery.md](out-for-delivery.md). `:notify? true` here means the package was alerted before and only its date moved: send that news too. |
| `:deliver-pending` | The page confirms the waiting reminder: deliver and acknowledge it with `:ack`. |
| `:correct-status` | The page contradicts the stored status: follow "Correct a status contradicted by an official page" in SKILL.md, then deliver the corrected reminder. |
| `:leave-pending` | The waiting reminder is not validated: leave it unacknowledged. |

`:ack` and `:deliver` also mark the same page result as told, so a reminder is never repeated as page news.

Never print tracking pages, addresses or recipient names. The sweep report includes lookup counts: checked, found, failed and notified.
