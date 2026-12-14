---
name: package-tracker
description: Use when tracking email packages and syncing delivery updates.
---

# Package Tracker

Read shipping email from injected providers, keep durable shipment state, and send only new or changed deliveries through an available adapter. Pure Clojure code lives in `logic/`; all side effects and their callers use `!` names under `plugin/`.

## Safety and privacy

- Mail access is read-only. Never mark seen, move, delete, flag or answer messages.
- Do not print message bodies or recipient addresses in chat, cron reports or logs.
- Runtime paths default outside the skill through `${HERMES_HOME}` in `config.edn`.
- Only extract fields supported by message text. Omit unknown dates, codes and carriers.
- Treat future expectations as non-events: "await the delivery attempt" is not a failed delivery.
- Use synthetic order numbers and tracking codes in fixtures. Scan for private identifiers before publishing.
- `scan` deletes normalized JSON mail only after the state write succeeds. Never delete source email.
- Never call checkout, purchase or order-cancellation tools.

## Courier status lookups

1. Prefer official carrier tracking URLs and preserve the exact localized URL as the user-facing tracking link.
   - Japan Post EMS exposes server-rendered history through `https://trackings.post.japanpost.jp/services/srv/search/direct?reqCodeNo1=<code>&locale=en`.
   - DHL Brazil Express has the user-facing link `https://www.dhl.com/br-pt/home/rastreamento.html?tracking-id=<code>&submit=1&inputsource=marketingstage`. For unattended integration, provision DHL's official tracking API rather than scraping its consumer tracking endpoint.
2. Treat a missing or blocked lookup as unknown, never as evidence that a shipment was not delivered. Third-party aggregators may be stale or return unrelated demonstration data, so do not use them to override an official or user-confirmed result.
   - Keep Portuguese delivery phrases distinct: `saiu para entrega ao destinatário` and `o carteiro saiu para entrega` mean out for delivery to Lollie, while `saiu para entrega ao remetente` means return to sender. `Objeto não entregue` and `carteiro não atendido` are failed attempts, never delivered. Put these specific exceptions before broader locale patterns and pin each with a regression test.
3. When Lollie supplies an official result, record it as user-confirmed with its source URL and keep that provenance distinct from automated retrieval.
4. An S10 suffix identifies the issuing postal operator's country. Never rewrite a unique `JP` code into `BR`; look for a separate Brazilian code in another shipping email.
5. Correios and LinkCorreios forms may require Cloudflare Turnstile. Do not bypass the verification. `https://www.ship24.com/track/<code>` can expose server-rendered Correios events; cite Ship24 as the retrieval source, not as a direct Correios response, and preserve the displayed time without inventing a timezone.
6. Correios's production SRO Rastro API is contract-restricted, not a universal anonymous recipient lookup. It uses `POST https://api.correios.com.br/token/v1/autentica` with Meu Correios plus an API access code, then `GET https://api.correios.com.br/srorastro/v1/objetos/<code>?resultado=T` with the bearer token. Confirm sender-contract eligibility before designing an integration.
7. PacoteVício documents its own intermediary API at `GET https://api.pacotevicio.dev/v1/track/<code>` with `X-API-Key`. Its public GitHub repository contains documentation only, so do not speculate about its upstream collection mechanism.

## Reconcile a confirmed delivery

When delivery is confirmed, record the shipment status. If Conduit Pulse is available, load [references/pulse.md](references/pulse.md) for its conditional reconciliation procedure. Without Conduit, do not attempt Pulse reads, closures or acknowledgements.

## Configuration

`config.edn` owns the schedule, locale files and runtime paths:

```clojure
{:schedule {:timezone "America/Sao_Paulo"
            :times ["03:00" "10:00" "15:00" "21:00"]}
 :locale-files ["src/package_tracker/en_us.edn"
                "src/package_tracker/pt_br.edn"]
 :messages-dir "${HERMES_HOME}/package-tracker/messages"
 :state-file "${HERMES_HOME}/package-tracker/tracking.edn"
 :tempfile "${HERMES_HOME}/package-tracker/tracking.edn.tmp"}
```

- Times are unique, strict 24-hour `HH:mm` values.
- `plugin.config/load-locales!` reads locale regex and date rules for pure extraction.
- `main!` loads config and locales once and injects `state-file` and `tempfile` into the store.
- Keep private overrides, runtime state and temporary mail outside the publishable skill.

## Run one sweep

Read [command.md](command.md) for exact CLI invocations before running commands. Run them from the skill directory.

1. Read `providers.edn`, using a private override when configured.
2. Fetch every `:command` provider with the documented `:fetch` command.
3. For every `:mcp` provider, call its configured `search-tool` and `read-tool`.
   - Search with `query: ["date:45d", "(tracking or rastreio or rastreamento or shipped or shipping confirmation or out for delivery or estimated delivery or order confirmed or pedido confirmado or pedido enviado or saiu para entrega or previsão de entrega)"]`, `sort: "newest-first"`, `page-size: 50`.
   - Follow `nextPage` with `page`, up to 50 envelopes per provider per sweep.
   - Treat search hits as candidates; IMAP text searches can return unrelated messages, so extract only from the read message.
   - Read each selected message immediately. Never use mutating mail tools.
   - Never reuse numeric IMAP IDs across sweeps or separate searches. Persist the RFC `messageId` as normalized `message-id` when available.
   - Write one JSON file per message into the configured `messages-dir`:

     ```json
     {
       "provider": "gmail",
       "mailbox": "[Gmail]/All Mail",
       "message-id": "stable RFC message ID or provider ID",
       "sent-at": "ISO-8601 date",
       "subject": "message subject",
       "from": {"name": "sender name or null", "email": "sender@example.invalid"},
       "body": "decoded text, or HTML with tags stripped"
     }
     ```

   - Keep only normalized fields. Never write raw headers, recipients, addresses or attachments.
4. Run the documented `:scan` command.
   - Treat order confirmations as pre-shipment updates. Baseline those older than two days instead of creating historical cards.
5. Choose the delivery plugin:
   - If Conduit Pulse is available, read [references/pulse.md](references/pulse.md) and follow it for every pending entry.
   - Otherwise, read [references/scheduler-chat.md](references/scheduler-chat.md) and deliver through the regular scheduler chat. This is the default and requires no Conduit installation.
   - Identical sweeps must not create duplicate deliveries.
6. Finish `[SILENT]` when nothing changed and nothing failed. Otherwise report only counts and failures, never private mail contents.

## Install or update cron entries

1. Run the documented `:schedules` command.
2. List existing package-tracker jobs with `cronjob_manage(action="list")`.
3. Create exactly one enabled job per returned time. Edit existing jobs rather than duplicating them.
4. Use `skills: ["package-tracker"]`, the returned expression and timezone, `catch_up: false`, `deliver: "origin"`, `failure_deliver: "inbox"`, and this prompt:

   > Run one package tracking sweep exactly as defined in the loaded package-tracker skill. Use read-only mail access and the durable outbox. Load references/pulse.md only when Conduit Pulse is available; otherwise load references/scheduler-chat.md. Acknowledge only successful plugin writes. Finish [SILENT] when nothing changed.

5. List jobs again and verify names, times, timezone and enabled state.

## Development

Use test-first changes. Unit tests live in `test/unit`; provider, filesystem, architecture and real-fixture tests live in `test/integration`. See [command.md](command.md) for test, lint and mutation commands. Follow `references/fixtures.md` when collecting or refreshing real-mail fixtures.

Architecture tests enforce short one-line docstrings, plugin placement and transitive `!` naming. Inspect every mutation survivor rather than weakening assertions to hide it.

Keep the README focused on open-source installation and use. Explain Hermes and the `logic/`/`plugin/` boundary with only occasional emoji, so the project stays welcoming without hiding operator detail.
