# NFe Archiver

Archive Brazilian NF-e and NFS-e PDFs from read-only email into a year- and category-organized Proton Drive tree. The implementation uses Clojure and Apache PDFBox, reads mail through the [Email Reader](../../email/email-reader/README.md) skill, and keeps a durable pending outbox between download and browser upload.

## Install

Prerequisites:

- Clojure CLI and a Java runtime
- The [Email Reader](../../email/email-reader/README.md) skill, installed at `email/email-reader` beside this skill's `productivity/` directory, with a `:proton` provider (himalaya 3.x)
- Hermes with a managed browser and, for unattended upload, a Proton Drive login in the browser vault

Link this skill **and Email Reader** into your Hermes skills directory, keeping the repository's relative paths (this skill reads mail through `:local/root "../../email/email-reader"`). If `clojure` reports `Local lib email-reader/email-reader not found`, Email Reader is missing from that path. Review `config.edn`, then place private naming and account overrides in `config.local.edn`. The default destination is `{:type :proton-drive :root "77_NFe" :override false}`; change `root` for another Proton Drive folder. `override false` ignores an existing file, while `override true` compares SHA-256 checksums before storing different content. Runtime files default to `${HERMES_HOME}/nfe-archiver` and are not published with the skill.

`:mail` names the Email Reader providers to read (`[:proton]` by default; add `:gmail` or another configured provider with a `config.local.edn` override), the date-free `:queries`, each run separately, and `:max-envelopes` per provider and query (5000), beyond which the summary reports a coverage gap.

No schedule or lookback is installed. Define timing only in your Hermes cron configuration.

## Use

Run `clojure -X:run :command :archive` from the skill directory. Follow `references/browser-upload.md` for the pending plan, then acknowledge each verified destination as documented in `command.md`.

Supported sources are PDF attachments, direct PDF links, and São Paulo NFS-e pages with a PDF iframe. Anti-bot challenges and pages without a direct PDF are reported separately and are not bypassed.

## Destination handlers

The default handler is Proton Drive with root `77_NFe`. Change `root` in `config.local.edn` for another Proton folder. Library users can pass a custom `Destination` implementation as `:destination-handler`, or select `{:type :injected :root "InjectedRoot"}` and inject `:upload!` and `:verify!` functions into `main!`. The `:deliver` command uses those effects and archives only verified documents.

## Architecture

Pure extraction, naming and outbox transitions live under `logic/`. Mail commands, validated HTTP, PDF reading, locked filesystem state and the CLI live under `plugin/`. Side-effecting functions and their callers use `!` names. The pending outbox is written before upload; acknowledgement requires destination verification and removes the local PDF. Archive and acknowledgement share a JVM and interprocess lock, with unique atomic tempfiles for every state write.

Tests use synthetic data only. Unit tests are offline under `test/unit`. Integration tests use real temporary files, generated PDFs, a local HTTP server and injected mail providers under `test/integration`.

## Verify

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
```

See `command.md` for mutation testing and exact operator commands.
