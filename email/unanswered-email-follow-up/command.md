# Unanswered Email Follow-up command reference

Exact shell invocations for operators. This file is documentation, not an auto-registered command.

## Prerequisites

Run from the skill directory. Configure `own-addresses` in a private provider file before fetching. Fetch fails closed when it is empty.

```bash
clojure -X:run :command :schedules
```

The default `:command` is `:scan`.

## Fetch command-backed providers

```bash
clojure -X:run :command :fetch :config '"/path/to/config.local.edn"'
```

Use private provider and configuration overrides with EDN string values:

```bash
clojure -X:run :command :fetch :config '"/path/to/config.local.edn"' :providers '"/path/to/providers.local.edn"'
clojure -X:run :command :scan :config '"/path/to/config.local.edn"' :providers '"/path/to/providers.local.edn"'
```

MCP providers are read by the Hermes agent with the configured search and read tools. They are not subprocesses. `:fetch` marks each MCP provider pending. Write each provider's messages as an owner-only JSON array outside the skill, then append them through the locked, generation-checked command:

```bash
clojure -X:run :command :stage :config '"/path/to/config.local.edn"' :providers '"/path/to/providers.local.edn"' :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :messages-file '"/path/to/mcp-messages.local.json"'
```

After complete collection, acknowledge that provider:

```bash
clojure -X:run :command :record-coverage :config '"/path/to/config.local.edn"' :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :errors []
```

On a provider failure or pagination cap, pass a sanitized error vector instead:

```bash
clojure -X:run :command :record-coverage :config '"/path/to/config.local.edn"' :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :errors '[{:error "pagination cap reached"}]'
```

Only currently pending providers and the exact current `:collection-id` are accepted. Fetch returns that ID and writes an incomplete staging marker before replacing the message cache. Scan saves a consumed marker before deleting input, so a second scan without fresh fetch preserves the report and exposes a coverage warning. Errors are address-redacted before persistence. A pending, failed, stale, or consumed collection remains visibly incomplete.

## Backfill oldest history

`config.edn` enables bounded historical backfill with `backfill-file` and `backfill-chunk-size`. The default cursor path is `${HERMES_HOME}/unanswered-email-follow-up/backfill-cursors.edn`, outside the skill repository. A private `config.local.edn` can override it for another Hermes home. This runtime file is owner-only, atomically replaced, and must never be committed or hand-edited. Use `backfill-cursors.example.edn` for its synthetic schema.

Run one bounded oldest-first chunk per command provider:

```bash
clojure -X:run :command :backfill :config '"/path/to/config.local.edn"' :providers '"/path/to/providers.local.edn"'
```

Each run starts or resumes from the oldest unprocessed message. Cursors persist RFC `Message-ID` and timestamp evidence, never numeric IMAP IDs. An oversized page stores its current page token and uses within-page RFC resume until the remainder is consumed. The next provider page token is persisted only after the current page is fully collected and every read succeeds. Zero-after-filter pages retain page progress without changing processed-count or replacing the RFC anchor. A blank or invalid page token falls back safely to page one with explicit coverage; a provider error for a stored token clears that token instead of retrying it forever. Expected chunk caps are progress, not completion. Valid messages from a partial chunk are deduplicated on retry, but its cursor advances only when every read succeeds. A missing RFC anchor is a visible coverage error.

Inspect sanitized progress without message IDs or addresses:

```bash
clojure -X:run :command :backfill-status :config '"/path/to/config.local.edn"'
```

Once every provider reports `:complete? true`, run `:scan` to include all staged history. An incomplete backfill makes `:fetch` resume the next bounded chunk automatically. After completion, `:fetch` uses `incremental-overlap-days`, deduplicates overlapping messages into the same persistent collection, and checkpoints the newest RFC anchor. Scans of that collection do not delete it, so still-unanswered historical threads remain visible. Configurations without `backfill-file` retain the legacy bounded-generation behavior.

## Scan normalized mail

```bash
clojure -X:run :command :scan :config '"/path/to/config.local.edn"' :providers '"/path/to/providers.local.edn"'
```

The scan reads `messages-dir`, updates `state-file` under locks using unique same-directory tempfiles, prints only counts, then removes temporary JSON messages. State writes are fsynced and must support atomic replacement; the skill fails instead of downgrading atomicity.

## Inspect and deliver the report

```bash
clojure -X:run :command :pending :config '"/path/to/config.local.edn"'
clojure -X:run :command :deliver :config '"/path/to/config.local.edn"'
```

Both print the current report as EDN when present, after removing private reply context, participant addresses, legacy source-message fields, and individual coverage envelope IDs. `:deliver` does not acknowledge transport delivery. With no report it prints nothing; the cron response is then `[SILENT]`. A pending coverage failure prints even when it has no candidates.

After delivery is explicitly confirmed, acknowledge the exact report ID:

```bash
clojure -X:run :command :ack :config '"/path/to/config.local.edn"' :report-id '"2026-12-14T08:00:00Z"'
```

A stale or missing report ID fails without clearing a newer report. A later scheduled scan refreshes the pending candidates.

## Development commands

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --project-root "$PWD" --filenames "$PWD/src,$PWD/test"
for source in $(find src -name '*.clj'); do
  clojure -M:mutate "$source" --mutate-all --test-command "clojure -M:test" \
    --test-roots test/unit,test/integration --no-coverage --max-workers 4 || exit 1
done
```
