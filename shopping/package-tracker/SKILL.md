---
name: package-tracker
description: Use when tracking packages or resolving delivery exceptions.
---

# Package Tracker

Read shipping email through the `email-reader` skill, keep durable shipment state, and send only new or changed deliveries through an available adapter. Pure Clojure code lives in `logic/`; all side effects and their callers use `!` names under `plugin/`.

## Requires

The [`email-reader`](../../email/email-reader/SKILL.md) skill, installed at `email/email-reader` beside this skill's `shopping/` directory. Load it together with this skill. If `clojure` reports `Local lib email-reader/email-reader not found`, install email-reader first, following its SKILL.md.

## Safety and privacy

- Mail access is read-only. Never mark seen, move, delete, flag or answer messages.
- Do not print message bodies or recipient addresses in chat, cron reports or logs. A delivery code goes only where [references/delivery-codes.md](references/delivery-codes.md) says.
- Runtime paths default outside the skill through `${HERMES_HOME}` in `config.edn`.
- Only extract fields supported by message text. Omit unknown product names, dates, codes and carriers.
- Treat future expectations and marketplace progress labels as non-events: "await the delivery attempt" is not a failed delivery, "will be shipped" is not a shipment, and an upcoming "Saiu para entrega Entregue" timeline is not out for delivery or delivered. "We will tell you when it is out for delivery" is an announcement: each locale lists such phrases under `:anticipated-status-patterns`. The same goes for delivery: `:delivered` rules match only wording that states it ("was delivered", "foi entregue", a "Delivered" label), never a bare "delivered" that a promise, a condition or a courier's slogan also holds. "Could not be delivered" is a failed attempt and "delivered to the carrier" only means shipped. Require a separate actual status sentence for the event.
- Do not turn an estimated-delivery phrase in a marketing newsletter into a shipment unless the same message also contains a shipping status or tracking code.
- Require order or parcel context in the same sentence as a delivery-status phrase. Status words alone also describe software releases and automated receipts, so they are not shipment evidence.
- Allow a labeled tracking code to establish parcel context across line breaks, then accept terse status lines elsewhere in that message. Pin software-announcement and payment-receipt negatives plus a legitimate multiline status with regression tests.
- Use synthetic order numbers and tracking codes in fixtures. Scan for private identifiers before publishing.
- Change the tracking state and the lookup log only through the commands in [command.md](command.md), never with a file tool or through `plugin.tracking-store`. Commands that save run one at a time and refuse unusable values; a hand edit skips both. After a refusal, fix the input or report it.
- `scan` deletes normalized JSON mail only after the state write succeeds. Never delete source email.
- Never call checkout, purchase or order-cancellation tools.

## Courier status lookups

1. Prefer official carrier tracking URLs and preserve the exact localized URL as the user-facing tracking link.
   - Japan Post EMS exposes server-rendered history through `https://trackings.post.japanpost.jp/services/srv/search/direct?reqCodeNo1=<code>&locale=en`.
   - DHL Brazil Express has the user-facing link `https://www.dhl.com/br-pt/home/rastreamento.html?tracking-id=<code>&submit=1&inputsource=marketingstage`. For unattended integration, provision DHL's official tracking API rather than scraping its consumer tracking endpoint.
   - YunExpress exposes direct official results at `https://www.yuntrack.com/parcelTracking?id=<code>`. Preserve the displayed local time and attribute last-mile events to the named last-mile carrier when present.
   - EXCARGO SP shipping mail links to the SistGlobal public portal `http://newportal.sistglobal.com.br:8073/newportal/?ID=<id>&IE=<ie>&NFe=<nfe>` (decode `&#x3D;` and `&amp;` from the email HTML). It renders events with JavaScript after a "Carregando nota(s)" spinner, so read it with the browser, not `web_extract`. `ENTREGA REALIZADA NORMALMENTE` means delivered.
2. Treat a missing or blocked lookup as unknown, never as evidence that a shipment was not delivered. Third-party aggregators may be stale or return unrelated demonstration data, so do not use them to override an official or user-confirmed result.
   - Keep Portuguese delivery phrases distinct: `saiu para entrega ao destinatário` and `o carteiro saiu para entrega` mean out for delivery to the recipient, while `saiu para entrega ao remetente` means return to sender. `Objeto não entregue` and `carteiro não atendido` are failed attempts, never delivered. Put these specific exceptions before broader locale patterns and pin each with a regression test.
3. When the user supplies an official result, record it as user-confirmed with its source URL and keep that provenance distinct from automated retrieval. Before asking whether a parcel arrived, read its saved entry: `:status-source :user-confirmed` means the user already said so. Look for a second entry of the same parcel too: a logistics company's mail can name the shop's tracking code only in its subject, which leaves one entry under the shop and one under the company.
4. An S10 suffix identifies the issuing postal operator's country. Never rewrite a unique `JP` code into `BR`; look for a separate Brazilian code in another shipping email.
5. Correios and LinkCorreios forms may require Cloudflare Turnstile. Do not bypass the verification. `https://www.ship24.com/track/<code>` can expose server-rendered Correios events; cite Ship24 as the retrieval source, not as a direct Correios response, and preserve the displayed time without inventing a timezone.
6. Correios's production SRO Rastro API is contract-restricted, not a universal anonymous recipient lookup. It uses `POST https://api.correios.com.br/token/v1/autentica` with Meu Correios plus an API access code, then `GET https://api.correios.com.br/srorastro/v1/objetos/<code>?resultado=T` with the bearer token. Confirm sender-contract eligibility before designing an integration.
7. PacoteVício documents its own intermediary API at `GET https://api.pacotevicio.dev/v1/track/<code>` with `X-API-Key`. Its public GitHub repository contains documentation only, so do not speculate about its upstream collection mechanism.

## On-demand marketplace order checks

When the user asks about a specific marketplace order rather than a mail sweep:

1. Open the signed-in marketplace order history, locate the exact order ID, and follow its own tracking link. Expand **all updates**: the summary can hide earlier attempts and the detailed carrier exception.
2. Extract the carrier and tracking code, then check the latest carrier status using the courier-lookup rules above. Compare event times across sources and attribute each status to its retrieval source.
3. Treat a newer **official or user-confirmed** carrier exception as the operational status when a marketplace page still promises another attempt or shows an old estimate. If only an aggregator shows the exception and its wording conflicts with an official or user-confirmed result, report the conflict as unconfirmed and give conditional next steps. Never claim a return to sender or recommend a replacement solely from an aggregator event.
4. For a **confirmed** return-to-sender event, do not suggest waiting for the current parcel or promise that redelivery can be arranged. Direct the user to the marketplace or seller's replacement/reshipment path; if the recorded failure was an unanswered courier, also advise arranging someone to receive the replacement.
5. For an Amazon Brazil third-party seller order, open **Problema com o pedido**, then **O pacote não chegou** and **Preciso de mais ajuda** to expose the seller-contact choices. To pursue delivery rather than a refund, select **Solicito uma substituição - o pacote não chegou**. Give the user the deep link and a paste-ready Portuguese message with the order ID, tracking code, latest exception, and an explicit request for reshipment and a new tracking code. Never click **Enviar** unless the user explicitly asks to submit it.
6. Lead with the latest status, then give the shortest actionable steps. Do not repeat the delivery address or unrelated order contents.

## Track an order that sends no mail

Some marketplaces, Mercado Livre for example, can send no shipping mail, so `:scan` never sees their orders. The config key `:no-mail-merchants` lists the user's. Treat another shop the same way when the user has an open order there and a mail search for the shop and order ID finds no shipping mail: ask the user before adding it to that list in `config.local.edn`. Never tell the user that a sweep will find an order of an unlisted shop by itself.

1. Follow the user's private notes first when they cover that marketplace, for example `shopping-protocol`'s `:skill-steer` file.
2. Open the marketplace's order list in the signed-in browser and list its open **parcels**. One order can hold several, each with its own page and date.
3. Run `:add-order` once per parcel ([command.md](command.md)). `:eta` is the last day of a shown range. Choose a short product name that is neutral on a lock screen: the command limits its length, not its meaning.

The command refuses an unlisted shop, a missing parcel ID and unusable values. Repeating it for a tracked parcel changes nothing, so run it for every open parcel in every sweep. It creates no notification: `:record-lookup` queues what changes later.

A lost sign-in hides every update from such a marketplace, its delivery codes included, so have the sweep tell the user once when it meets a login page, even in a quiet sweep. When a page shows the order as cancelled, tell the user and run `:remove-shipment`.

## Track a mailed order the sweeps missed

A sweep reads only the newest `:max-envelopes` matches, so an order whose last mail is weeks old (a pre-order, a long delay) can be open and untracked. When the user names or shows such an order:

1. Find its mail through email-reader, read-only: search the shop's sender over a longer period and match the order ID or title locally. Mail often shortens a title, so try its first words too. A screenshot usually lacks the order ID: take it from the mail, or ask.
2. Put only that message, normalized as `:fetch` writes it, into its own private folder, and run `:scan` with `:messages-dir` pointing there. The scan deletes the file afterwards. Don't raise the cap for a whole sweep instead: old mail then returns as dozens of finished parcels that look open.
3. Record what the order page or the user's screenshot shows with `:record-lookup`: status, date and, as `:product`, a short name that is neutral on a lock screen. The date matters: a parcel stays in the sweeps while its expected date is ahead. Without one it leaves them `:lookback-days` after its last news, so tell the user.
4. Rehearse both commands first with a `:config` of their own, whose `:state-file`, `:tempfile`, `:lookup-log` and `:messages-dir` point to copies, and check that exactly one shipment is added and no other changes.
5. The news now waits in the outbox. When the user reported it themselves, tell them it is tracked and run `:ack` with the printed `:news-id` and `:pulse-id '"chat"'`, or the next sweep sends it again.

A screenshot of the signed-in order page is also good evidence for a tracked parcel whose page is `blocked` for the agent: record it as `:found`.

## Resolve a payment-processor shipment card

When a shipment is known only by a payment sender such as PayPal:

1. Read the receipt for the seller, items and transaction date, then search every configured mail provider for the seller and exact order ID. Correlate by seller plus items or amount, never by payment sender alone.
2. Treat payment-sent wording and automated email-sent footers as non-shipping text. Require an actual order or parcel shipment phrase, a labeled tracking code or a carrier event before saying the order shipped.
3. Report the store, order ID, contents when they disambiguate the purchase, shipping service and tracking code separately. A selected shipping service is not proof of carrier acceptance; without a tracking code or carrier scan, say the physical location is unknown.
4. Ensure Pulse text names the merchant or shipment contents, never only the payment processor. Inspect existing cards before creating a correction, and do not add a duplicate merely to rewrite an already-done card.

## Remove a false shipment

1. Run `:remove-shipment` with the exact shipment ID. It drops the shipment, its reminder and its lookups together.
2. When Pulse is available, use [references/pulse-reconciliation.md](references/pulse-reconciliation.md) for feed access. Close only an exact still-open card or brief line, never an already-done card or a whole brief, and verify no open match remains.

Mail still inside the lookback window can bring a false shipment back at the next scan: fix the wording rule that produced it, with a regression test.

## Correct a status contradicted by an official page

`:record-lookup` corrects it. What an official page shows replaces the mailed status, and the waiting reminder is rebuilt, or dropped when the user already heard the same. Older mail cannot bring the wrong status back, with one exception: a delivery or return mail that was sent before the page was read but scanned after it still counts, and the next page check settles it.

- When the page shows another product name, pass it as `:product`.
- It refuses a parcel whose delivery the user confirmed.
- When mail extraction caused the mismatch, add a sanitized real-mail regression covering the misleading context and the official correction; otherwise other parcels meet the same false status.

## Reconcile a confirmed delivery

When the user says a parcel arrived, run `:confirm-delivery` ([command.md](command.md)) with the exact tracking-code shipment key or, when no tracking code exists, the exact merchant-and-order key. A delivery read on a page needs no confirmation: `:record-lookup` stores and queues it. An `<order>/<parcel>` key covers only that parcel. In both cases, if Conduit Pulse is available, load [references/pulse.md](references/pulse.md) to close older open cards for that parcel. Without Conduit, do not attempt Pulse reads, closures or acknowledgements.

## Configuration

`config.edn` owns the schedule, locale files, runtime paths and mail search:

```clojure
{:schedule {:timezone nil ; required, set yours in config.local.edn
            :times ["03:00" "10:00" "15:00" "21:00"]}
 :alerts {:lead-minutes 2
          :quiet-hours {:from "22:00" :to "07:30"}}
 :locale-files ["src/package_tracker/en_us.edn"
                "src/package_tracker/pt_br.edn"
                "..."]
 :messages-dir "${HERMES_HOME}/package-tracker/messages"
 :state-file "${HERMES_HOME}/package-tracker/tracking.edn"
 :tempfile "${HERMES_HOME}/package-tracker/tracking.edn.tmp"
 :lookup-log "${HERMES_HOME}/package-tracker/lookups.json"
 :no-mail-merchants []
 :mail {:reader-config "../../email/email-reader/config.edn"
        :providers []
        :lookback-days 45
        :max-envelopes 100
        :query-terms ["tracking" "rastreio" "..."]}}
```

- Times are unique, strict 24-hour `HH:mm` values.
- `:alerts` sets when an out-for-delivery alert comes: `:lead-minutes` after the command runs (at least 1), or the end of `:quiet-hours` at night. Remove `:quiet-hours` to alert at any time.
- `:mail :providers` names provider IDs configured in email-reader. The public default is empty: set them in the gitignored `config.local.edn`, which deep-merges over `config.edn` (`cp config.local.example.edn config.local.edn`).
- `:reader-config` is relative to this directory. Each sweep searches `date:<lookback-days>d` and any of the `:query-terms`, newest first, up to `:max-envelopes` per provider. Keep each term one plain ASCII word (with `subject:` or `body:` when it is too common): Proton Mail misses phrases and accented words without a gap. When a status gains a new wording, check that a listed word finds it.
- `:no-mail-merchants` names the shops whose orders come from their order pages, because they send no shipping mail. Without `:lookup-log`, the log is `${HERMES_HOME}/package-tracker/lookups.json`, wherever the state file is.
- `plugin.config/load-locales!` reads locale regex and date rules for pure extraction.
- Keep private overrides, runtime state and temporary mail outside the publishable skill.

## Run one sweep

Read [command.md](command.md) for exact CLI invocations before running commands. Run them from the skill directory.

1. Run the documented `:fetch` command. It reads every configured provider through email-reader, read-only, and writes one normalized JSON file per message into `messages-dir`: provider, mailbox, message ID, sent-at, subject, sender, body and the page links of an HTML mail (`:links`, which can be the only thing that names a parcel).
2. Check the printed summary:
   - `:errors` lists providers or messages that could not be read. Report them; never hide one.
   - `:coverage` notes caps, such as `:envelope-cap-reached` when more than `:max-envelopes` messages matched. They are normal and not failures, but mail older than the listed messages was not read in this sweep.
   - `:awaiting-staging` lists `:mcp` providers. For each, follow steps 1 to 4 of email-reader's [references/mcp-staging.md](../../email/email-reader/references/mcp-staging.md) with the same query and cap, but skip its step 5: instead run this skill's `:fetch` with `:provider` and `:staged-file`, which reads and then deletes the file.
3. Search hits are candidates only: IMAP text searches can return unrelated messages, and extraction reads the message itself.
4. Run the documented `:scan` command.
   - Treat order confirmations as pre-shipment updates. Baseline those older than two days instead of creating historical cards.
5. Run the documented `:codes` command, then `:alerts`. Queue each delivery code following [references/delivery-codes.md](references/delivery-codes.md), and send each out-for-delivery alert to Pulse at once, or queue it for the final response when Pulse cannot deliver it, following [references/out-for-delivery.md](references/out-for-delivery.md). The shipping mail is enough evidence for both: do not wait for a carrier check.
6. Run `:open-shipments`. For each shop in its `:no-mail-merchants`, first add the open parcels (see "Track an order that sends no mail"), then run it again when any was added. Try an online check for every shipment it lists and record each one with `:record-lookup`, following [references/carrier-lookups.md](references/carrier-lookups.md). Never skip one because its mail looks recent. Its answer holds exactly what to send: mail and page news share one outbox.
7. Choose the delivery plugin for the remaining entries:
   - If Conduit Pulse is available, read [references/pulse.md](references/pulse.md) and follow it for every remaining entry.
   - Otherwise, read [references/scheduler-chat.md](references/scheduler-chat.md) and deliver through the regular scheduler chat. This is the default and requires no Conduit installation.
   - Identical sweeps must not create duplicate deliveries.
8. Finish `[SILENT]` when nothing changed, nothing failed, no delivery code was due, every reminder was sent through Pulse and no out-for-delivery alert used the fallback. Otherwise report the delivery codes as printed, and beside them only counts, failures and fallback alerts, never private mail contents. When the job's prompt calls it a quiet sweep, drop the routine counts, failed lookups and unchanged lookup results: report only delivery codes, fallback alerts, reminders printed by `:deliver` or otherwise not sent to Pulse, and mail or command failures.

## Install or update cron entries

1. Run the documented `:schedules` command. When it is refused with `:invalid-timezone`, ask the user for their timezone and set `:schedule :timezone` in `config.local.edn`: never guess it.
2. List existing package-tracker jobs with `cronjob_manage(action="list")`.
3. Create exactly one enabled job per returned time. Edit existing jobs rather than duplicating them.
4. Use `skills: ["email-reader", "package-tracker"]`, the returned expression and timezone, `catch_up: false`, `deliver: "inbox"`, `failure_deliver: "inbox"`, and this prompt. `deliver: "local"` would hide a fallback alert. On create, also name `enabled_toolsets` (at least `web`, `browser`, `terminal`, `file` and `skills`, plus `conduit` when that plugin is installed): a new job that only messages the user otherwise gets read-only tools and cannot run the sweep commands:

   > Run one package tracking sweep exactly as defined in the loaded package-tracker skill. Use read-only mail access and the durable outbox. Right after the scan, send delivery codes per references/delivery-codes.md and out-for-delivery alerts per references/out-for-delivery.md. Load references/pulse.md only when Conduit Pulse is available; otherwise load references/scheduler-chat.md. Acknowledge only successful plugin writes. Finish [SILENT] when nothing changed.

5. When the user wants a single routine report a day, append this to every other job's prompt: `This is a quiet sweep: finish [SILENT] unless a delivery code was due, an out-for-delivery alert used the fallback, :deliver printed reminders, a changed carrier result was not sent to Pulse, or mail or a command failed.`
6. List jobs again and verify names, times, timezone, delivery target and enabled state.

## Development

Use test-first changes. Unit tests live in `test/unit`; provider, filesystem, architecture and real-fixture tests live in `test/integration`. See [command.md](command.md) for test, lint and mutation commands. Follow `references/fixtures.md` when collecting or refreshing real-mail fixtures.

When a locale gains a labeled carrier, add both an isolated extraction regression and a sanitized real-mail fixture asserting merchant, order, carrier, tracking code and intentionally absent status. A labeled tracking code can create a shipment even when carrier extraction misses it, so asserting only the code hides the parser gap and pushes avoidable carrier resolution into the online lookup.

When enrichment changes any field in the notification fingerprint, add a base-to-current state test with a user-confirmed delivery. Preserve the delivered status and source, suppress pending reminders, and advance the last-notified fingerprint; otherwise a parser upgrade can requeue a completed delivery as a new notification.

For locale-status or product-extraction changes, include the surrounding receipt or footer text that made the phrase ambiguous, a genuine shipping positive control and an assertion on the final Pulse text. Extraction-only tests miss misleading merchant labels, while a narrowed pattern without a positive control can suppress real courier updates. Include a long product name to prove that truncation cannot hide the exception, order or tracking code.

Architecture tests enforce short one-line docstrings, plugin placement and transitive `!` naming. Inspect every mutation survivor rather than weakening assertions to hide it.

Keep the README focused on open-source installation and use. Explain Hermes and the `logic/`/`plugin/` boundary with only occasional emoji, so the project stays welcoming without hiding operator detail.
