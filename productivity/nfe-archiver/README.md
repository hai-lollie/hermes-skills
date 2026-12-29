# NFe Archiver

Archive Brazilian NF-e and NFS-e PDFs from email (marking it as read only if you opt in) into a year- and category-organized Proton Drive tree. The implementation uses Clojure and Apache PDFBox, reads mail through the [Email Reader](../../email/email-reader/README.md) skill, and keeps a durable pending outbox between download and verified upload.

## Install

Prerequisites:

- Clojure CLI, a Java runtime and `curl`
- The [Email Reader](../../email/email-reader/README.md) skill, installed at `email/email-reader` beside this skill's `productivity/` directory, with at least one provider of type `:himalaya` (himalaya 3.x). Email Reader ships no providers, so define yours in its `config.local.edn`
- The [Proton Drive Handler](../../file-management/proton-drive-handler/README.md) skill, installed at `file-management/proton-drive-handler` the same way, and the Proton Drive CLI (`proton-drive`) signed in with `PROTON_DRIVE_CREDENTIALS_STORE=pass`
- Only for the browser fallback: Hermes with a managed browser and a Proton Drive login in the browser vault

Link this skill, **Email Reader and Proton Drive Handler** into your Hermes skills directory, keeping the repository's relative paths (this skill reads mail through `:local/root "../../email/email-reader"`). If `clojure` reports `Local lib email-reader/email-reader not found`, Email Reader is missing from that path. Review `config.edn`, then place private naming, classification, destination and provider selection overrides in `config.local.edn`. Mail accounts belong in Email Reader's configuration. Runtime files default to `${HERMES_HOME}/nfe-archiver` and are not published with the skill.

`:mail` names the Email Reader providers to read (required, none by default: set for example `{:mail {:providers [:proton]}}` in `config.local.edn`, or `archive` is refused with `:no-mail-providers`; only `:himalaya` providers can download attachments), `:search-terms` (names searched in sender, subject and body, for issuers whose invoices come from a billing system), the date-free `:queries`, each run separately, and `:max-envelopes` per provider and query (5000), beyond which the summary reports a coverage gap.

No schedule or date limit is installed. Define the schedule in your Hermes cron configuration, and limit how far back a sweep searches with dated queries in `config.local.edn` (see "Date window" in [SKILL.md](SKILL.md)).

## Use

Run `clojure -X:run :command :archive` from the skill directory. Then run `deliver` (see `command.md`): the Proton Drive CLI uploads each pending file and archives it once the stored copy's SHA-256 matches. `references/browser-upload.md` is the fallback for entries reported as `:browser-required`.

Supported sources are PDF attachments (declared `application/pdf`, or named `.pdf`), direct PDF links, and São Paulo NFS-e pages with a PDF iframe. A PDF is archived only when its text has a 44-digit access key (with a valid check digit) or a 50-digit national identifier, a recipient CPF/CNPJ and an issue date. Other readable PDFs are deleted from the runtime directory without being counted. Pages that load but offer no PDF, anti-bot challenges among them, are counted as challenges and are not bypassed. Failed requests are counted as errors.

Only invoices and things to pay are filed; everything else is dropped, and `:bill-exclusions` lists phrases that keep a non-invoice from being filed. Recurring bills without an access key, and password-protected PDFs, work from private per-sender rules (`:bills`, `:pdf-passwords`, `:owner-tax-id`); see "Bills and locked files" in `SKILL.md`. Unlocked PDFs are stored without their password.

Set `{:mail {:mark-read? true}}` to mark mail as read once its documents are verified in the destination. Bills that do not state automatic debit stay unread until a payment reminder exists; see "Mark saved mail as read" in `SKILL.md`.

## Destination handlers

The default destination is `{:type :proton-drive :override false}`. It sets no `:root`, so documents go under Proton Drive's root folder, as `<year>/<shopping|health>/<file>.pdf`. To file them under a folder, set `{:destination {:root "Invoices"}}` in `config.local.edn`. To be told when an upload can't delete its private temporary copy, and have the clean-up retried, set the Drive Handler's `:cleanup-retry` there too: `{:destination {:cleanup-retry {:deliver "inbox"}}}`. It needs Hermes. When no retry could be scheduled, or the setting is missing, `:deliver` counts the copy under `:cleanup-failed`; look for a `snapshot*` folder in `<runtime-dir>/proton-drive/staging` and remove it with the Drive Handler's `:clean-up` command.

**Upgrading:** earlier versions read `:proton` when no provider was set, so name yours before the next `archive` run. Earlier versions also built in a destination folder and more health terms. Health terms now match whole words, so write a stem with a trailing `*`. File names are now the same for every category; documents already uploaded keep their old names. Before the next `archive` run, set `:destination :root` to the folder that holds your earlier uploads, or new documents land at the drive root. List every health term you need in `:classification :health-terms`.

Both the CLI and the browser procedure apply `:override`. With `false`, an existing file is left untouched and the entry stays pending unless the SHA-256 checksums match. With `true`, identical content counts as uploaded and different content replaces the file after verification. `:injected` destinations always report `:override false`, and their `upload!` handles duplicates.

With Proton Drive, `:deliver` falls back to `:browser-required` when the CLI is missing or signed out, or when the destination sets `:effects-provider :browser`. Those entries stay pending for the browser procedure, followed by `ack`. Library users can pass a custom `Destination` implementation as `:destination-handler`, or select `{:type :injected :root "InjectedRoot"}` and inject `:upload!` and `:verify!` functions into `main!`. The `:deliver` command uses those effects and archives only verified documents.

## Architecture

Pure extraction, naming and outbox transitions live under `logic/`. The Email Reader adapter, validated HTTP, PDF reading, locked filesystem state and the CLI live under `plugin/`. Side-effecting functions and their callers use `!` names. The pending outbox is written before upload; acknowledgement requires destination verification and removes the local PDF. Archive and acknowledgement share a JVM and interprocess lock, with unique atomic tempfiles for every state write.

Tests use synthetic data only. Unit tests are offline under `test/unit`. Integration tests use real temporary files, generated PDFs, a local HTTP server and injected mail providers under `test/integration`.

## Verify

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
```

See `command.md` for mutation testing and exact operator commands.
