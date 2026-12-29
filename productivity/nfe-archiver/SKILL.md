---
name: nfe-archiver
description: Use when archiving Brazilian invoices and bills.
---

# NFe Archiver

Read Brazilian fiscal documents from email and archive their PDFs under a Proton Drive root. Pure Clojure domain code lives in `logic/`; mail, PDF, download, state and command side effects live in `plugin/`.

## Requires

The [`email-reader`](../../email/email-reader/SKILL.md) skill at `email/email-reader` and the [`proton-drive-handler`](../../file-management/proton-drive-handler/SKILL.md) skill at `file-management/proton-drive-handler`, both beside this skill's `productivity/` directory. Load them together with this skill. `Local lib proton-drive-handler/proton-drive-handler not found` means the handler is missing: install it first. If `clojure` reports `Local lib email-reader/email-reader not found`, install email-reader first, following its SKILL.md. `:mail :providers` names the email-reader providers to read. The public list is empty: when `archive` is refused with `:no-mail-providers`, ask the user which mailboxes to read and set them in `config.local.edn` (for example `{:mail {:providers [:proton :gmail]}}`). `:mail :queries` are provider search queries; the public list looks at senders, subjects and bodies. `:mail :search-terms` lists names to look for in all three, for issuers whose invoices arrive from a city or billing system: put their legal name or address in `config.local.edn`. A term cannot hold quotes or backslashes. Each query runs separately, up to `:max-envelopes` per provider and query. A message found by several queries is archived once. The `archive` summary lists unread mail under `:errors` and caps under `:coverage`; report both. Both name a query only by `:query-number`, so configured names never reach reports. It counts from 1 through `:queries` followed by the `from:`, `subject:` and `body:` searches of each non-blank term, a repeated query keeping only its first place. An empty search configuration is refused.

## Scope and safety

- Support PDF attachments (declared `application/pdf`, or any type with a `.pdf` file name, always verified by the `%PDF-` signature and the fiscal content), direct PDF links, and São Paulo NFS-e pages whose iframe resolves to a PDF. When a mail's attachment is read as an invoice, its links that fail are counted under `:covered-links`, not as challenges or errors.
- Read mail only, except to mark saved mail as read when the owner turned `:mail :mark-read?` on (see "Mark saved mail as read"). Never move, delete, answer or otherwise flag messages, and never mark mail by hand.
- Do not infer a date range, lookback, interval or schedule. The owner chooses them; the checked-in query list contains no dates (see "Date window").
- Skip anti-bot challenges and pages without a direct PDF. Do not solve challenges automatically in this skill.
- Require HTTPS for downloads. Validate scheme, host and resolved public addresses on every manual redirect, require the `%PDF-` signature regardless of declared MIME type, limit response bytes, and never execute page scripts in the downloader.
- Classify from PDF content: a document mentioning any `:classification :health-terms` entry is `health`; every other fiscal document is `shopping`. A term matches whole words (a plural `s` allowed), ignoring case and accents, so `clinica` does not match "clinicamente"; end it with `*` to match a stem (`radiolog*`). The public list holds generic medical services, pharmacies, laboratories and clinics. A `config.local.edn` list replaces it, so repeat the public terms you keep.
- Use the issue year and recipient tax ID from the PDF. A 44-digit access key needs a valid check digit, plus either a real state, month and model or a "chave de acesso" label. The issue date is preferably the one that agrees with the month inside the access key or national identifier, else the one after the emission label; the issuer and invoice number come from that key too. A recipient section wins; otherwise the document's only CPF is the recipient, and a document naming two is skipped.
- Keep mail bodies in memory. Persist only pending document metadata, challenge references and verified archive state. Do not print the plan, recipient IDs or health details in chat or cron reports.
- Never acknowledge an upload until its exact Proton Drive destination is visible and verified, with an ISO-8601 offset timestamp. Require the expected SHA-256 fingerprint to match both pending state and local bytes. Archive and acknowledgement share a JVM and interprocess state lock, and every state write uses a unique atomic tempfile.

## Archive one sweep

1. Read [command.md](command.md) and run the `archive` command from the skill directory.
2. The command searches the configured mailbox, downloads candidates, reads PDF text, applies naming rules, and atomically writes the outbox and private pending plan.
3. Run `deliver`. It uploads every pending entry with the Proton Drive CLI, downloads the stored copy, and archives an entry only when its SHA-256 matches. No browser is needed.
4. Only when the summary reports `:browser-required`, follow [references/browser-upload.md](references/browser-upload.md) only for plan entries whose `:delivery-status` is `:browser-required` (`local-path`, `remote-path`, `fiscal-id`, `sha256`). A `:plan-error` in the summary means the plan is stale: upload nothing from it. `:drive-cli-unavailable` means the CLI is missing or signed out: report that too. Report `:needs-review` and `:ignored` entries, which stay pending, instead of uploading them another way.
5. Re-run `archive` after a failure. A pending fiscal ID has one outbox entry and keeps its first downloaded PDF while that file is intact and the new download is byte for byte the same, or prints the same text (only print stamps may differ: the date stamped before the issuer CNPJ, or an "Impresso em <date> às <time>" line) and draws the same: images, lines, and where and in what colour the text is painted (text used as a clip, like annotations, cannot be compared). An interrupted upload can then still match its checksum. Anything else replaces it and is counted under `:revised`, including a changed download with annotations or over 50 pages, which cannot be compared: tell the user. A pending PDF changed on disk is kept and reported under `:errors` as `:changed-local-pdf`; an archived fiscal ID does not return to the outbox: a later download of it is discarded, even a corrected one. A colliding destination receives a fiscal-ID suffix rather than overwriting another invoice.

## What is filed, and exclusions

Only two kinds of document are ever uploaded:

- **Invoices**: NF-e, NFS-e and DANFE, recognised by their access key or national identifier.
- **Things to pay**: utility bills, credit card bills and other bills, recognised by a due date **and** wording that asks for payment (a total to pay, a payment slip or barcode, automatic debit).

**Exclusions.** Everything else is dropped: bank and investment statements, brokerage trade notes, payment receipts and transfer confirmations, income reports, contracts, policies, terms and marketing. `:bill-exclusions` lists phrases that drop a non-invoice even when its sender has a `:bills` rule (a document with a valid access key or national identifier is an invoice and is always filed); `:subject-exclusions` does the same from the mail subject only, for paid slips: a bill may mention an earlier paid one inside. A `config.local.edn` list replaces the public one, so repeat the entries you keep. Never add a `:bills` rule, or remove an exclusion, to get something in that the owner does not have to pay. When unsure, do not upload: ask.

## Bills and locked files

Invoices need no setup. Recurring bills and password-protected PDFs need a rule in `config.local.edn`, and writing those rules is the operator's job: the commands only apply them.

```clojure
{:bills {"gas.example" {:company "example-gas" :category "utility-bills"}}
 :pdf-passwords {"gas.example" "000"}
 :owner-tax-id "000.000.000-00"}
```

Rules are keyed by sender domain (subdomains included, the most specific one wins). They trust the From address, which can be forged: check a bill with the company before paying it. A sender with a `:bills` rule has its PDFs filed under `<year>/<category>/`, invoices included; a bill is a PDF with a due date (`vencimento`) that asks for payment, filed by the day its mail arrived (Brazil time), the only CPF it prints, formatted or bare after "CPF" (else `:owner-tax-id`) and the rule's company. `:category` and `:company` are lowercase words joined by hyphens; a new category's folder is created on upload. Each company's bills are identified apart, so renaming a rule's `:company` makes its bills look new. A password-protected PDF is opened with its sender's `:pdf-passwords` entry and stored **without** a password.

The plan lists only what the latest sweep saw: after a sweep with any `:errors` or `:coverage` entry, run it again. After each `archive`, work through the private plan:

1. **`:locked`** (a password is missing or wrong). Read the whole body of that mail with email-reader and look for the rule, in any wording, for example "informe os cinco primeiros dígitos do seu CPF" or "composta pelos 03 primeiros dígitos". Do not only search for "senha". Work out the value from the owner's own data, add it under `:pdf-passwords`, keep the file at mode `0600`, and run `archive` again. Never guess or try combinations the mail does not state. Never print a password or tax ID in chat, reports or commits. If the mail states no rule, report the sender and stop. A locked file that is not an invoice or a bill (a statement, a trade note) needs no password: skip it.
2. **`:unclassified`** (a bill with no rule). Identify the issuer from the sender domain and the company printed in the PDF. Search the web when what it does is not obvious. Add a `:bills` rule (and make later sweeps find its mail: the sender domain in `:mail :search-terms`, or dated queries when a date window is set): `utility-bills` (power, water, gas, telephone, internet), `credit-card-bills` (card statements a bank asks you to pay), or a new category for another kind of bill. Leave a payment slip for an invoice already filed without a rule, and say which you skipped.

## Mark saved mail as read

Off by default: `{:mail {:mark-read? true}}` in `config.local.edn` turns it on. After every command, mail is marked read once every document read from it is archived, which means its stored copy was verified. Mail with a locked or unclassified file, a failed link, a challenge or an error stays unread; links covered by an attached invoice do not count. So does mail whose copy is not the one stored: a revised document (every mail carrying it), or a later, different copy of an archived one. Mail without its own Message-ID is never marked. Each message is normally marked once, so the owner can set it unread again (a crash between flagging and saving could flag it a second time). Turning the option on also marks invoice mail archived earlier, on the next `archive`; bill mail archived before stays unread, since nothing checked whether it needs a reminder. The summary counts `:marked-read` and `:mark-read-failed` (retried by the next command).

**Bills not on automatic debit.** A bill whose mail and PDF do not state automatic debit stays unread, counted under `:to-remind`, until the owner has a reminder. An advert to enrol, an "if you use automatic debit" line, or a note that an earlier bill was debited is not a statement. When several bills are owed at once, one reminder listing them is enough; say which are already past due. For each entry under `:reminders` in the private plan:

1. Create a reminder for the next day that names the company and says to pay the bill. Add the due date and amount when the mail or PDF states them clearly; never guess them. Use Pulse (`conduit_pulse_add` with tomorrow's date) when it is available. Otherwise schedule a one-time job for the next morning with `deliver: "inbox"` that says the same, so it lands in the owner's Inbox. In a run that cannot do either, list the bills in your final answer and leave them owed.
2. Only after the reminder is confirmed, run `clojure -X:run :command :reminded :fiscal-id '"<id from the plan>"'`. It clears the entry and marks the mail.

Reminders are only owed for bills archived while the option is on.

## Destination dependency injection

`plugin.destination/Destination` defines `remote-path`, `upload-policy`, `upload!` and `verify!`. Proton Drive is the default implementation, and it runs through [`proton-drive-handler`](../../file-management/proton-drive-handler/SKILL.md), a code dependency at `file-management/proton-drive-handler`: the Proton Drive CLI first, the browser only when the CLI is missing, signed out or disabled with `:effects-provider :browser`. A browser upload requires explicit destination confirmation before acknowledgement.

Library callers can supply `:destination-handler` with their own implementation, or configure `{:type :injected :root "InjectedRoot"}` and pass `:upload!` and `:verify!` functions to `main!`. Run `main!` with `:command :deliver` after `archive`. A document is archived only when an uploaded result is followed by literal `{:verified true}`. Proton `:action` results are normalized to `:browser-required`, `:ignored`, `:needs-review`, or `:uploaded`; browser-required, ignored and needs-review outcomes remain pending and preserve local files. A checksum-matched ignore is treated as already uploaded, then follows the same verified acknowledgement path. A prebuilt custom implementation is preferred for reusable integrations; EDN holds only the descriptor, not executable code.

## Configuration

`config.edn` contains the mail settings, date-free query terms, destination handler, runtime paths and empty naming rules. The default destination is `{:type :proton-drive :override false}`. It sets no `root`, so documents go under Proton Drive's root folder; set `root` to use a folder. `override false` never uploads over an existing file; a checksum match can archive after verification, while different or unverified content remains pending. `override true` requires matching SHA-256 verification before storing different content. The destination also accepts the Drive Handler's `:effects-provider`, `:drive-cli`, `:sign-in` and `:cleanup-retry` keys; the handler's own `config.local.edn` is not read. `config.local.edn` is ignored by git and recursively overrides nested settings without discarding their public siblings. Runtime paths expand `${HERMES_HOME}`.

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

## Date window

A sweep is limited by prefixing each `:mail :queries` entry in `config.local.edn` with a `date:` term, for example `date:3d` for a rolling window. `:search-terms` searches are never dated and would read all history, so with a window keep `:search-terms []` and write dated `from:`, `subject:` and `body:` queries for each name or sender, repeating the public queries (a local list replaces them).

Keep a rolling window longer than the time between sweeps, with room for missed runs: `date:3d` suits a daily sweep, not a weekly one. Mail that ages out between two sweeps is never searched, and no coverage gap reports it. After missed or incomplete sweeps, widen the window back to the last complete one before returning to the usual length.

Before narrowing a window, run `archive` and `deliver` over the wider one until a sweep has no `:errors` and an empty `:coverage` (a `:coverage` entry is a reached cap, and a listing that stopped early for any other reason, such as `:page-token-repeated`, is an error; both mean mail may be left unread), and its challenges and its locked, unclassified and failed files are resolved or the owner accepts losing them: mail that falls outside the new window is not searched again. Outbox entries and owed reminders stay.

## Cron boundary

Create or edit the cron entry at the cron configuration level, using the user's chosen expression and timezone. Do not add a schedule to the skill configuration. Use `skills: ["email-reader", "proton-drive-handler", "nfe-archiver"]`, `catch_up: false`, and a prompt such as:

> Run one NFe archiver sweep exactly as defined in the loaded skill. Read mail only, except for the marking the skill itself does. Run `archive`, then `deliver`, then create the reminders the plan lists and run `reminded` for each. Use Proton Drive's web app with the browser vault only for entries `deliver` reports as browser-required, verify each destination, then acknowledge it. Finish [SILENT] when there are no pending uploads, challenges, errors, coverage gaps or owed reminders. Report only counts, never plan contents or recipient identifiers.

If the CLI is unavailable and Proton Drive has no saved login, stop scheduled uploads and ask for a masked vault entry. Anti-bot challenge links remain pending review and must not block other documents.

## Development

Use test-first changes. Unit tests live in `test/unit`; filesystem, HTTP, architecture and complete workflow tests live in `test/integration`. See [command.md](command.md) for test, lint and mutation commands. Use synthetic identifiers and PDF text in every committed fixture.
