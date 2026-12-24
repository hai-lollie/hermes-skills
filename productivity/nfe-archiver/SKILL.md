---
name: nfe-archiver
description: Use when archiving Brazilian NF-e/NFS-e email to Proton Drive.
---

# NFe Archiver

Read Brazilian fiscal documents from email and archive their PDFs under a Proton Drive root. Pure Clojure domain code lives in `logic/`; mail, PDF, download, state and command side effects live in `plugin/`.

## Requires

The [`email-reader`](../../email/email-reader/SKILL.md) skill at `email/email-reader` and the [`proton-drive-handler`](../../file-management/proton-drive-handler/SKILL.md) skill at `file-management/proton-drive-handler`, both beside this skill's `productivity/` directory. Load them together with this skill. `Local lib proton-drive-handler/proton-drive-handler not found` means the handler is missing: install it first. If `clojure` reports `Local lib email-reader/email-reader not found`, install email-reader first, following its SKILL.md. `:mail :providers` names the email-reader providers to read: `[:proton]` by default, and more can be added through `config.local.edn` (for example `{:mail {:providers [:proton :gmail]}}`). `:mail :queries` are provider search queries; the public list looks at senders, subjects and bodies. `:mail :search-terms` lists names to look for in all three, for issuers whose invoices arrive from a city or billing system: put their legal name or address in `config.local.edn`. A term cannot hold quotes or backslashes. Each query runs separately, up to `:max-envelopes` per provider and query. A message found by several queries is archived once. The `archive` summary lists unread mail under `:errors` and caps under `:coverage`; report both. Both name a query only by `:query-number`, its position in `:queries` followed by the three searches of each term, so configured names never reach reports. An empty search configuration is refused.

## Scope and safety

- Support PDF attachments (declared `application/pdf`, or any type with a `.pdf` file name, always verified by the `%PDF-` signature and the fiscal content), direct PDF links, and São Paulo NFS-e pages whose iframe resolves to a PDF. When a mail's attachment is read as an invoice, its links that fail are counted under `:covered-links`, not as challenges or errors.
- Read mail only. Never mark seen, move, delete, flag or answer messages.
- Do not infer a date range, lookback, interval or schedule. Cron configuration owns those choices. The checked-in query list contains no dates.
- Skip anti-bot challenges and pages without a direct PDF. Do not solve challenges automatically in this skill.
- Require HTTPS for downloads. Validate scheme, host and resolved public addresses on every manual redirect, require the `%PDF-` signature regardless of declared MIME type, limit response bytes, and never execute page scripts in the downloader.
- Classify from PDF content: a document mentioning any `:classification :health-terms` entry is `health`; every other fiscal document is `shopping`. A term matches whole words (a plural `s` allowed), ignoring case and accents, so `clinica` does not match "clinicamente"; end it with `*` to match a stem (`radiolog*`). The public list holds generic medical services, pharmacies, laboratories and clinics. A `config.local.edn` list replaces it, so repeat the public terms you keep.
- Use the issue year and recipient tax ID from the PDF. The issue date is the one that agrees with the month inside the access key or national identifier; the issuer and invoice number come from that key too. A recipient section wins; otherwise the document's only CPF is the recipient, and a document naming two is skipped.
- Keep mail bodies in memory. Persist only pending document metadata, challenge references and verified archive state. Do not print the plan, recipient IDs or health details in chat or cron reports.
- Never acknowledge an upload until its exact Proton Drive destination is visible and verified, with an ISO-8601 offset timestamp. Require the expected SHA-256 fingerprint to match both pending state and local bytes. Archive and acknowledgement share a JVM and interprocess state lock, and every state write uses a unique atomic tempfile.

## Archive one sweep

1. Read [command.md](command.md) and run the `archive` command from the skill directory.
2. The command searches the configured mailbox, downloads candidates, reads PDF text, applies naming rules, and atomically writes the outbox and private pending plan.
3. Run `deliver`. It uploads every pending entry with the Proton Drive CLI, downloads the stored copy, and archives an entry only when its SHA-256 matches. No browser is needed.
4. Only when the summary reports `:browser-required`, follow [references/browser-upload.md](references/browser-upload.md) only for plan entries whose `:delivery-status` is `:browser-required` (`local-path`, `remote-path`, `fiscal-id`, `sha256`). A `:plan-error` in the summary means the plan is stale: upload nothing from it. `:drive-cli-unavailable` means the CLI is missing or signed out: report that too. Report `:needs-review` and `:ignored` entries, which stay pending, instead of uploading them another way.
5. Re-run `archive` after a failure. A pending fiscal ID has one outbox entry and keeps its first downloaded PDF while that file is intact and the new download prints the same content (only the date stamped before the issuer CNPJ may differ), so an interrupted upload can still match its checksum. A download with different content replaces it and is counted under `:revised`: tell the user. A pending PDF changed on disk is kept and reported under `:errors` as `:changed-local-pdf`; an archived fiscal ID does not return to the outbox. A colliding destination receives a fiscal-ID suffix rather than overwriting another invoice.

## Destination dependency injection

`plugin.destination/Destination` defines `remote-path`, `upload-policy`, `upload!` and `verify!`. Proton Drive is the default implementation, and it runs through [`proton-drive-handler`](../../file-management/proton-drive-handler/SKILL.md), a code dependency at `file-management/proton-drive-handler`: the Proton Drive CLI first, the browser only when the CLI is missing, signed out or disabled with `:effects-provider :browser`. A browser upload requires explicit destination confirmation before acknowledgement.

Library callers can supply `:destination-handler` with their own implementation, or configure `{:type :injected :root "InjectedRoot"}` and pass `:upload!` and `:verify!` functions to `main!`. Run `main!` with `:command :deliver` after `archive`. A document is archived only when an uploaded result is followed by literal `{:verified true}`. Proton `:action` results are normalized to `:browser-required`, `:ignored`, `:needs-review`, or `:uploaded`; browser-required, ignored and needs-review outcomes remain pending and preserve local files. A checksum-matched ignore is treated as already uploaded, then follows the same verified acknowledgement path. A prebuilt custom implementation is preferred for reusable integrations; EDN holds only the descriptor, not executable code.

## Configuration

`config.edn` contains the mail settings, date-free query terms, destination handler, runtime paths and empty naming rules. The default destination is `{:type :proton-drive :override false}`. It sets no `root`, so documents go under Proton Drive's root folder; set `root` to use a folder. `override false` never uploads over an existing file; a checksum match can archive after verification, while different or unverified content remains pending. `override true` requires matching SHA-256 verification before storing different content. The destination also accepts the Drive Handler's `:effects-provider`, `:drive-cli` and `:sign-in` keys; the handler's own `config.local.edn` is not read. `config.local.edn` is ignored by git and recursively overrides nested settings without discarding their public siblings. Runtime paths expand `${HERMES_HOME}`.

Naming rules are optional:

```clojure
{:naming {:issuer-names {"00000000000100" "ExampleIssuer"}
          :subject-names [{:pattern "Example Gadget" :name "ExampleGadget"}]}}
```

Issuer rules support recurring documents from one provider. Subject rules support purchases whose product name appears in email. Without a rule, the name is the company that most likely issued the document: the legal name printed on it (receipt stub or service provider block, or the brand in its trailing parentheses), else the sender's display name, else the sender's own domain. It is shortened to at most four lowercase words without legal suffixes. Billing and free-mail senders are never used as the company. After a sweep, check the inferred names and add an `:issuer-names` rule for any that read badly. Different invoices never share a destination path.

Month abbreviations are Portuguese. Every document, health and shopping alike, is `{tax-id}-NFe-{Month}-{day}-{company}-{invoice number}-nfe.pdf`, the number padded to six digits and any unknown part left out. Without a `root`, paths start at the year:

```text
2026/shopping/00000000000-NFe-Dez-07-example-000123-nfe.pdf
2026/health/00000000000-NFe-Fev-02-ExampleIssuer-000099-nfe.pdf
2026/health/00000000000-NFe-Mar-03-AnotherIssuer-000100-nfe.pdf
```

All identifiers above are synthetic examples.

## Cron boundary

Create or edit the cron entry at the cron configuration level, using the user's chosen expression and timezone. Do not add a schedule to the skill configuration. Use `skills: ["email-reader", "proton-drive-handler", "nfe-archiver"]`, `catch_up: false`, and a prompt such as:

> Run one NFe archiver sweep exactly as defined in the loaded skill. Use read-only mail access. Run `archive`, then `deliver`. Use Proton Drive's web app with the browser vault only for entries `deliver` reports as browser-required, verify each destination, then acknowledge it. Finish [SILENT] when there are no pending uploads, challenges or errors. Report only counts, never plan contents or recipient identifiers.

If the CLI is unavailable and Proton Drive has no saved login, stop scheduled uploads and ask for a masked vault entry. Anti-bot challenge links remain pending review and must not block other documents.

## Development

Use test-first changes. Unit tests live in `test/unit`; filesystem, HTTP, architecture and complete workflow tests live in `test/integration`. See [command.md](command.md) for test, lint and mutation commands. Use synthetic identifiers and PDF text in every committed fixture.
