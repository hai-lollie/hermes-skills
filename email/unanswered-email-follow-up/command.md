# Unanswered Email Follow-up command reference

Exact shell invocations for operators. This file is documentation, not an auto-registered command.

## Prerequisites

Run from the skill directory. The [email-reader](../email-reader/SKILL.md) skill must sit at `email/email-reader` beside this skill, with the accounts configured in its `config.local.edn`. Name the provider IDs to read and set `own-addresses` in this skill's gitignored `config.local.edn`; it is deep-merged over `config.edn` automatically. Fetch fails closed when `own-addresses` is empty.

```bash
clojure -X:run :command :schedules
```

The default `:command` is `:scan`. `:schedules` needs `:schedule :timezone` in `config.local.edn`. Every command accepts `:config '"/path/to/config.edn"'` to use another config file; its sibling `config.local.edn` is merged in the same way.

## Fetch

```bash
clojure -X:run :command :fetch
```

Fetch reads every configured provider except `:mcp` ones through email-reader, newest first, within `:mail :lookback-days`, `:max-envelopes` and `:max-pages` per provider. It prints counts, sanitized `:errors`, the `:collection-id`, and the `:mcp-providers` still awaiting staging. While the backfill of a persistent configuration is incomplete, fetch runs one backfill chunk instead.

MCP providers are read by the Hermes agent with MCP tools; they are not subprocesses. Stage each one in an owner-only file following email-reader's [MCP staging procedure](../email-reader/references/mcp-staging.md) steps 1 to 4, then add it to the current collection through the locked, generation-checked command:

```bash
clojure -X:run :command :stage :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :staged-file '"/path/to/gmail.staged.json"'
```

Staging records that provider's coverage from email-reader's gaps (a reached cap, unreadable messages, a missing staged page) and deletes the staged file whatever the outcome, including when the configuration cannot be loaded or the collection is stale. When MCP collection failed before anything could be staged, record the failure instead:

```bash
clojure -X:run :command :record-coverage :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :errors '[{:error "search tool unavailable"}]'
```

Only currently pending providers and the exact current `:collection-id` are accepted. Fetch returns that ID and writes an incomplete staging marker before replacing the message cache. Scan saves a consumed marker before deleting input, so a second scan without fresh fetch preserves the report and exposes a coverage warning. Errors are address-redacted before persistence. A pending, failed, stale, or consumed collection remains visibly incomplete.

## Backfill oldest history

`config.edn` enables bounded historical backfill with `backfill-file` and `backfill-chunk-size`. It applies when every configured provider pages by itself (email-reader `:himalaya` providers, or `:command` providers whose search command has a `{page}` or `{page-token}` placeholder). The default cursor path is `${HERMES_HOME}/unanswered-email-follow-up/backfill-cursors.edn`, outside the skill repository. A private `config.local.edn` can override it for another Hermes home. This runtime file is owner-only, atomically replaced, and must never be committed or hand-edited. Use `backfill-cursors.example.edn` for its synthetic schema.

Run one bounded oldest-first chunk per provider:

```bash
clojure -X:run :command :backfill
```

Each run starts or resumes from the oldest unprocessed message. Cursors persist RFC `Message-ID` and timestamp evidence; a provider envelope ID is held only to resume a chunk that reached its cap or a failed read (`:resume-envelope-id`). An oversized page stores its current page token and the envelope ID of the last message read (email-reader's `:after-envelope-id`) until the remainder is consumed, so a page of messages without RFC Message-IDs is still read to its end. Its RFC Message-ID, when it has one, is kept beside it (`:resume-message-id`): an envelope listed under the same ID with another Message-ID, as after a mailbox was renumbered, is not taken for it, and the mailbox restarts at page one. The incremental pass does the same with `:incremental-continuation-envelope-message-id`. A cursor written before the envelope ID was kept resumes after its RFC Message-ID; one that has only the envelope ID resumes by it once, without that check. A chunk that ends in the middle of a page at a message without any ID, or with an ID the page repeats, cannot be resumed: the cursor stays and coverage names the reason. At the end of a page such a chunk resumes at the next page instead. A chunk that ends exactly at the end of a page stores that last message too: the next run lists the page again to find it, so mail that deletions moved onto a page already read is not missed, and a last message no longer on that page restarts the mailbox at page one. The next provider page token is persisted only when the current page is fully collected and has no last message to name; a read that fails keeps the position at that read (see below). Zero-after-filter pages retain page progress without changing processed-count or replacing the RFC anchor. A blank or invalid page token falls back safely to page one with explicit coverage: when the provider rejects the stored page token itself, or the RFC anchor is no longer on its page, the mailbox restarts at page one and re-read messages are deduplicated. A resumed read that finds an empty last page (no envelopes, no next page, with or without a missing in-page anchor) restarts the mailbox at page one once, with the coverage note `Backfill page token past the end; restarting at page one once`, because deletions can move unread mail onto earlier pages. The cursor remembers that restart (`:restarted-after-empty-end?`), so the same empty end on the fresh pass completes the backfill instead of restarting again. Any other provider error for a stored token, such as an outage, keeps the cursor for the next run. Expected chunk caps are progress, not completion. A read that fails stops the chunk there (email-reader retries a failed mail command first, but not a timeout or an invalid reply, so one attempt may be all): the cursor advances through the messages read before it, in listing order, and the next run starts at the failed message (on its page, after the envelope read just before it, held as `:resume-envelope-id`, or at that page's top). A page-top retry must meet that exact message: the cursor keeps the failed envelope as `:stopped-envelope-id`, and when a run reads on from that page without meeting it (a deletion moved it onto an earlier page), the backfill restarts at page one with the coverage error `Retried message moved; restarting at page one` (duplicates are skipped), so it never completes while that message is unread; the incremental pass restarts its pass the same way. A run that reads past it forgets it. A provider without envelope IDs (a command provider listing only RFC Message-IDs) is tracked by `:stopped-message-id` instead, with the same rules; unanswered learns that Message-ID from the envelope whose read failed. A page-top stop at a message with neither ID cannot be retried in place, so that pass restarts at page one with the coverage error `Failed message has no ID; restarting at page one`. A chunk that only records a stop marker reports `:advanced? false`. Nothing after the failed read is read in that run. The failure stays visible as the coverage note `Read failed; the next run resumes at it` (a note, not a blocking error: the history before it is complete, so the report refreshes as partial history). A chunk whose first read fails advances nothing. The incremental pass works the same way: it continues from the failed read on the next fetch, while the newest message stays the pending checkpoint until the pass completes. When a pass stops at the same message (same envelope ID, Message-ID, or, for a message with neither, the same envelope digest) for `:stuck-read-skip-after-runs` runs in a row (3; `nil` never skips), that run skips past it and keeps reading. Only runs where that read was the only failure count; search failures, other blocking gaps and stops after a moved page-top retry never do. A skip reads on within the run's envelope and page caps, which the whole command shares (only a page with nothing left after the skip lets it list one more); a skip with no envelope budget left is deferred (`:deferred-skips`) and the next run starts past it. The count (`:stuck-read`) survives restarts at page one and resets when the message is read, another message becomes the stop, or the collection is rebuilt. Skipped messages stay in `:skipped-read-ids` until read, rebuilt, or expired after `:skipped-read-expiry-days` (30; `nil` never expires; `:skipped-read-at` holds each first skip time, and untimed records are timed at their first load), appear as the coverage note `Unreadable messages skipped` with a count, keep coverage partial, and `:backfill-status` shows `:skipped-read-count`. A run that expires records notes `Skipped reads expired` with a count; that note does not keep coverage partial, and an expired message met again counts its failed reads afresh. A message skipped before is skipped at once when met again. See the README's Stuck reads section.

Inspect sanitized progress without message IDs or addresses:

```bash
clojure -X:run :command :backfill-status
```

Once every provider reports `:complete? true`, the backfill is finished. Until then `:scan` already reports the history read so far as a partial-history report (`:partial-history? true`, per-provider `:backfill` progress in its coverage; see the README), and an incomplete backfill makes `:fetch` resume the next bounded chunk (`:backfill-chunk-size`, 1000 by default) automatically. An undecodable envelope never blocks a cursor: it is skipped, and the mailbox cursor keeps its ID in `:skipped-envelope-ids` until a later read succeeds (or the collection is rebuilt under a new fingerprint); skips himalaya reports without an ID are counted once per listing page (retries and resumes of a page do not add) and kept until the collection is rebuilt. Coverage and `:backfill-status` show a running total per provider (`Undecodable envelopes skipped` with a count, `:skipped-envelope-count`), and coverage stays incomplete while any envelope is skipped. After completion, `:fetch` uses `incremental-overlap-days` (7 by default, under the 2000-envelope `:max-envelopes` cap), stops before each mailbox's last processed RFC Message-ID (email-reader's `:until-message-id`), deduplicates overlapping messages into the same persistent collection, and checkpoints the newest RFC anchor. The window reaches back to that checkpoint's date when it is older than the overlap, so the checkpoint is always inside the searched window. A checkpoint can still vanish (for example, a message promoted when a stopped pass completed, then deleted): when a pass reads its whole window without finding a checkpoint whose date is known, it completes on the history it read, promotes its newest message, and records the coverage note `Incremental checkpoint no longer found; the pass completed on the history read` instead of failing on every run. A pass whose read stopped first keeps its prefix progress and the previous checkpoint, and defers that note until a later run finishes the pass. The previous checkpoint is kept until that pass completes. A checkpoint without a known date still reports `Incremental cursor not found within overlap` as before. A capped incremental page keeps the reader's last envelope ID (email-reader's `:after-envelope-id`) with its page token until that page is finished, so the next fetch resumes right after it even when that message has no RFC Message-ID; a finished page moves on with the next page token alone. When the provider rejects a stored incremental page token, or the incremental continuation is no longer on its page, only the incremental pass restarts: the next fetch begins at page one, newest-first, and still stops at the last processed message. The finished backfill (phase, completion, processed count and backfill anchors) is kept, and the rejection stays visible as a coverage error. Scans of that collection do not delete it, so still-unanswered historical threads remain visible. Configurations without `backfill-file`, or with any `:mcp` provider, use bounded disposable generations instead.

A cursor file written before the move to email-reader carries the legacy fingerprint (every provider typed `:command`). It is accepted once and rewritten to the current fingerprint, so its cursors continue. Coverage written under that same legacy fingerprint for the adopted collection is accepted by `:scan` too, so a manual scan after the upgrade works without a new fetch; any other fingerprint is still refused.

## Scan normalized mail

```bash
clojure -X:run :command :scan
```

The scan reads `messages-dir`, updates `state-file` under locks using unique same-directory tempfiles, prints only counts, then removes temporary JSON messages. State writes are fsynced and must support atomic replacement; the skill fails instead of downgrading atomicity.

## Inspect and deliver the report

```bash
clojure -X:run :command :pending
clojure -X:run :command :deliver
```

Both print the current report as EDN when present, after removing private reply context, participant addresses, legacy source-message fields, and individual coverage envelope IDs. `:deliver` does not acknowledge transport delivery. With no report it prints nothing; the cron response is then `[SILENT]`. A pending coverage failure prints even when it has no candidates, and so does a partial-history report: its `:coverage` shows each provider's `:backfill` progress and any `:notes`, and candidates not yet revalidated carry `:carried-over? true`. Candidates whose latest message is older than `:report-max-age-days` (365 by default, `nil` to disable) are left out of the printed report but stay stored; `:hidden-older-count` says how many.

After delivery is explicitly confirmed, acknowledge the exact report ID:

```bash
clojure -X:run :command :ack :report-id '"2026-12-14T08:00:00Z"'
```

A stale or missing report ID fails without clearing a newer report. A later scheduled scan refreshes the pending candidates.

## Development commands

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --project-root "$PWD" --filenames "$PWD/src,$PWD/test"
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  for source in $(find src -name '*.clj'); do
    clojure -M:mutate "$source" --mutate-all --test-command "bash $H" \
      --test-roots test/unit,test/integration --no-coverage --max-workers 4 || break
  done
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files and an absolute path to `email-reader` before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes.
