# NFe Archiver

Archive Brazilian NF-e and NFS-e PDFs from read-only email into a year- and category-organized Proton Drive tree. The implementation uses Clojure, Apache PDFBox and Himalaya, with a durable pending outbox between download and browser upload.

## Install

Prerequisites:

- Clojure CLI and a Java runtime
- Himalaya 3.x with a read-only configured mail account
- Hermes with a managed browser and, for unattended upload, a Proton Drive login in the browser vault

Copy this skill into your Hermes skills directory. Review `config.edn`, then place private naming and account overrides in `config.local.edn`. Runtime files default to `${HERMES_HOME}/nfe-archiver` and are not published with the skill.

No schedule or lookback is installed. Define timing only in your Hermes cron configuration.

## Use

Run `clojure -X:run :command :archive` from the skill directory. Follow `references/browser-upload.md` for the pending plan, then acknowledge each verified destination as documented in `command.md`.

Supported sources are PDF attachments, direct PDF links, and São Paulo NFS-e pages with a PDF iframe. Anti-bot challenges and pages without a direct PDF are reported separately and are not bypassed.

## Architecture

Pure extraction, naming and outbox transitions live under `logic/`. Mail commands, HTTP, PDF reading, filesystem state and the CLI live under `plugin/`. Side-effecting functions and their callers use `!` names. The pending outbox is written before upload; acknowledgement requires destination verification and removes the local PDF.

Tests use synthetic data only. Unit tests are offline under `test/unit`. Integration tests use real temporary files, generated PDFs, a local HTTP server and injected mail providers under `test/integration`.

## Verify

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
```

See `command.md` for mutation testing and exact operator commands.
