# Unanswered Email Follow-up for Hermes Agent

A public-safe Hermes skill that finds older unanswered email threads with Clojure and prepares language-matching follow-up drafts. It never sends replies or modifies mail.

## What it does

- Reads Gmail, Proton Mail or any other mailbox read-only through the [Email Reader](../email-reader/README.md) skill
- Uses native thread IDs, RFC references, and a conservative subject/participant fallback
- Finds direct incoming requests and incoming responses to earlier outgoing messages
- Excludes newsletters, automated senders, malformed records, and messages inside the cutoff
- Produces a subject, one-line summary, and language-matching reply suggestion
- Backfills the whole mailbox history in resumable chunks, then fetches only newer mail
- Keeps bounded plain-text drafting context and durable report state outside the source tree
- Supports Monday and Thursday 08:00 schedules in your timezone
- Stays silent when there are no matches

It does **not** send replies, mark seen, move mail, delete mail, or change flags.

## Requirements

- Hermes Agent
- Clojure CLI
- The [Email Reader](../email-reader/README.md) skill, installed at `email/email-reader` beside this skill, with at least one configured mail provider
- Babashka for integration fixture commands
- A private `own-addresses` list in `config.local.edn`

## Install

Clone the repository and link this skill **and Email Reader** into the active Hermes skills directory, keeping their relative paths (this skill reads mail through `:local/root "../email-reader"`):

```bash
git clone <repository-url> hermes-skills
cd hermes-skills
mkdir -p ~/.hermes/skills/email
ln -s "$PWD/email/email-reader" ~/.hermes/skills/email/email-reader
ln -s "$PWD/email/unanswered-email-follow-up" ~/.hermes/skills/email/unanswered-email-follow-up
cd ~/.hermes/skills/email/unanswered-email-follow-up
clojure -M:test
```

If `clojure` reports `Local lib email-reader/email-reader not found`, Email Reader is missing from that path.

For another Hermes profile, install under that profile's `$HERMES_HOME` instead. Ask Hermes to reload skills, then use `/unanswered-email-follow-up`.

## Configure

Mail providers are configured once, in Email Reader (its `config.local.edn`). This skill names the ones to read in the `:mail` section of `config.edn`; the public default reads none. Choose yours, and the addresses you send from, in the gitignored `config.local.edn` beside `config.edn`, which is deep-merged over it:

```bash
cp config.local.example.edn config.local.edn
chmod 600 config.local.edn
```

```clojure
{:mail {:providers [:proton :gmail]}
 :own-addresses ["owner@example.invalid"]}
```

- Set `own-addresses` to every identity used for sending mail. Fetch fails closed when the list is empty or blank, so sent mail cannot be mistaken for an incoming request.
- `:mail :providers` lists Email Reader provider IDs, in reading order. An empty list, an ID Email Reader does not configure, an unknown provider type, and duplicate provider IDs are all rejected so staging and coverage remain unambiguous. Which accounts to read (for example Proton only, or Proton plus Gmail) is a configuration choice.
- Set `{:schedule {:timezone "Area/City"}}` in `config.local.edn`, with your zone's IANA name. There is no default: without it, `:schedules` is refused. **Upgrading:** earlier versions shipped a timezone, so set yours before you reinstall the cron jobs. Installed jobs keep their own.
- Review query terms, lookback, envelope and page budgets, schedule, cutoff, locale paths, backfill chunk size, and incremental overlap. If you move locale files, update their paths too.
- Never commit private overrides, owner addresses, real cursor files, message bodies, or runtime state.

`config.edn` defines the public defaults:

```clojure
{:schedule {:timezone nil ; required, set yours in config.local.edn
            :weekdays [:monday :thursday]
            :times ["08:00"]}
 :unanswered-after-days 7
 :report-max-age-days 365
 :stuck-read-skip-after-runs 3
 :skipped-read-expiry-days 30
 :locale-files ["src/unanswered_email_follow_up/en_us.edn"
                "src/unanswered_email_follow_up/pt_br.edn"]
 :messages-dir "${HERMES_HOME}/unanswered-email-follow-up/messages"
 :state-file "${HERMES_HOME}/unanswered-email-follow-up/follow-ups.edn"
 :backfill-file "${HERMES_HOME}/unanswered-email-follow-up/backfill-cursors.edn"
 :backfill-chunk-size 1000
 :incremental-overlap-days 7
 :own-addresses []
 :mail {:reader-config "../email-reader/config.edn"
        :providers []
        :lookback-days 90
        :max-envelopes 2000
        :max-pages 100
        :query-terms []}}
```

`:reader-config` is resolved relative to `config.edn`. `:max-envelopes` (2000) and `:max-pages` bound each provider per fetch; `:backfill-chunk-size` (1000) bounds each provider per backfill chunk. After the backfill, each fetch reads back `:incremental-overlap-days` (7) newest-first and stops at the last message already read; the 7-day overlap keeps a busy mailbox well under the 2000-envelope cap, so the incremental pass does not report `pagination cap reached`.

`:unanswered-after-days` and `:report-max-age-days` accept at most 1000000 days.

`:report-max-age-days` (365) limits what `:pending` and `:deliver` print to candidates whose latest message is at most that many days old, measured from the run's clock (`:at` when given). Older candidates stay in the stored report and keep their latest-message evidence, so a later scan still clears or replaces them correctly; they are only hidden. The printed report then carries `:hidden-older-count` and `:report-max-age-days`, so you can see how many were hidden; a candidate without a known date is always shown. The filter applies to carried-over candidates too. Set it to `nil` (for example in `config.local.edn`) to show every candidate; a config that omits the key still uses 365.

`:stuck-read-skip-after-runs` (3) is how many runs in a row a pass may stop at the same failed read before the last of them skips past it; see [Stuck reads](#stuck-reads). Set it to `nil` to never skip; a config that omits the key still uses 3. Any other value must be a positive integer: `"3"`, `0` or a negative count fails when the config loads.

`:skipped-read-expiry-days` (30) is how long a skip record lasts; see the Record bullet under [Stuck reads](#stuck-reads). Set it to `nil` to keep skip records until the message is read or the collection is rebuilt; a config that omits the key still uses 30. It is validated like the run count.

### Migrating from `providers.local.edn`

Earlier versions read a private `providers.local.edn` with `:command` or `:mcp` descriptors and took `:providers` on every command. That file and option are gone:

1. Configure each account once in Email Reader's `config.local.edn` (`:himalaya` for accounts the himalaya CLI reaches, `:mcp` for accounts only MCP tools reach), keeping the same provider IDs and mailboxes as before.
2. Move `own-addresses` and the provider IDs into this skill's `config.local.edn` as shown above, plus `:mail :query-terms` when the old file had any.
3. Drop `:providers` from your commands and cron prompts.

Existing backfill cursors continue. The cursor fingerprint no longer includes the provider type, and a cursor file stored under the legacy fingerprint (the same IDs, mailboxes, query terms and own addresses with every provider typed `:command`) is accepted once and rewritten to the new fingerprint on the next save.

## Staged MCP workflow

Providers typed `:mcp` in Email Reader are read by Hermes with MCP tools, not by this skill. `:fetch` reads every other provider, starts a fresh collection, and lists the MCP providers under `:mcp-providers` as pending coverage. For each of them, Hermes stages the raw search pages and message reads in a private file following Email Reader's [MCP staging procedure](../email-reader/references/mcp-staging.md) (steps 1 to 4), then runs:

```bash
clojure -X:run :command :fetch
clojure -X:run :command :stage :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :staged-file '"/path/to/gmail.staged.json"'
clojure -X:run :command :scan
clojure -X:run :command :deliver
```

`:stage` reads the staged file through Email Reader, adds its messages to the collection, records that provider's coverage (its gaps become coverage errors), and deletes the file whatever the outcome (Email Reader only reads it; `:stage` alone deletes it). A staged file that cannot be read at all (for example malformed JSON) records a coverage error but keeps the provider pending, so a corrected file can be staged into the same collection; a valid file, even an empty one, resolves the provider. MCP staging requires a `:mcp` descriptor, the current collection ID, and a provider still pending in that collection: a provider already staged or recorded, or one the collection never assigned, is refused (and its file still deleted). When an MCP provider cannot be staged at all, record the failure with `:record-coverage` instead. Only `:stage` deletes a `:staged-file`; other commands leave it alone. A configuration with any MCP provider uses this bounded disposable workflow; resumable backfill needs every provider to page by itself.

## Resumable backfill

When every configured provider can page by itself (`:himalaya`, or a `:command` provider whose search command takes a page placeholder), the skill keeps the whole mailbox history. `:fetch` runs one bounded oldest-first chunk per provider until the backfill completes, then switches to incremental fetches. Inspect progress with opaque cursor IDs:

```bash
clojure -X:run :command :backfill
clojure -X:run :command :backfill-status
```

`:scan` reports the history read so far while the backfill continues, so the report refreshes from the first chunk on. Such a report carries `:partial-history? true` and its coverage lists each provider's `:backfill` progress (`:processed-count` and `:complete?`), so it is never mistaken for full coverage:

```bash
clojure -X:run :command :scan
clojure -X:run :command :deliver
```

In a partial-history report, new candidates from the history read so far appear. An earlier candidate is dropped or replaced only when the scan actually read that candidate's latest message: each stored candidate privately keeps that message's identity (`:latest-evidence`: its RFC Message-ID, or, when it has none, its scoped envelope ID together with its sent-at and thread identity, so a renumbered envelope holding another message does not match; a message with neither a Message-ID nor an envelope ID and sent-at has no evidence, and such a candidate is always carried) and the provider fingerprint of the configuration that produced it. Earlier candidates whose latest message has not been read stay, marked `:carried-over? true` (not revalidated), and they take precedence over a fresh candidate for the same thread built only from older messages. Earlier candidates from a different provider configuration (another fingerprint, or older reports with none) are not carried into a partial-history report. A candidate found in old history may still have a reply further on that the backfill has not reached. Real failures (a failed search, or a provider outage) block like before: the report keeps the earlier candidates and lists the failures, and a stale or mismatched collection is still refused. A read that fails (a failed mail command is retried first; a timeout or an invalid reply is not) stops its pass at that message instead (the next run resumes there); everything before it was read, so it is reported as the coverage note `Read failed; the next run resumes at it` and the report refreshes as partial history.

An envelope the provider cannot decode (himalaya lists it as an error and exits 3) never blocks a cursor: backfill and incremental passes move past it. Each mailbox cursor in the backfill cursor file records the skipped envelope IDs (`:skipped-envelope-ids`). The list grows with new skips; an ID leaves it only when that envelope is later read successfully. Himalaya can report a skipped envelope without an ID; such skips cannot be matched to a later read, so they are counted per listing page (email-reader tags each gap with its page token). Within a backfill pass, `:skipped-unidentified-pages` keeps the most each page ever showed, so a retried chunk or a capped resume on the same page never counts it twice, while distinct pages add up and a failed attempt's count stays. A restart at page one folds the pass total into `:skipped-unidentified-count` (the highest total seen) and starts a new pass; an incremental run counts its own window and raises that floor only when it saw more. The reported total is the larger of the floor and the current pass, kept until the collection is rebuilt. Restarts keep both records, and only a rebuilt collection (a new fingerprint) starts afresh. Coverage carries a running total per provider, for example `{:provider :proton :note "Undecodable envelopes skipped" :count 1}`, with no message content, and `:backfill-status` shows `:skipped-envelope-count`. While any envelope stays skipped, coverage is not complete, even after the backfill finished, so the report stays a partial-history report: it refreshes everything read and keeps the note visible. The MCP `:stage` and `:record-coverage` paths keep these notes too and never mark coverage complete over them.

### Stuck reads

A read that fails stops its pass, and the next run starts at that message again. When a pass (backfill or incremental) stops at the same message for `:stuck-read-skip-after-runs` runs in a row (3 by default), the third run skips past it in the same run and keeps reading:

- **Same message:** the same envelope ID (`:stopped-envelope-id`), else the same RFC Message-ID (`:stopped-message-id`). A message with neither is identified by a SHA-256 digest of its listed envelope without its flags, so the same ID-less message matches across runs even after deletions move it, and the digest stores no content. When such a message stops its pass at the top of a later page, the pass still restarts at page one on each failed run, and the count survives those restarts; on the skipping run the pass reads on from that message's page instead, so it never loops.
- **Counting:** each mailbox cursor keeps `:stuck-read` (`{:identity [...] :runs n}`). Only a stop where nothing else failed counts: a failed search, a refused page token, a lost anchor or any other blocking gap in the same run leaves the count unchanged, so outages never lead to a skip. A stop reached after a page-top retry lost its message (`Retried message moved; restarting at page one`) neither counts nor skips, because the pass restarts instead. The count resets when that message is read, when a different message becomes the stop, when that message itself is skipped, or when the collection is rebuilt; a run that does not reach the message (even one that skips another) keeps it.
- **Skipping:** the skipping run hides that one message from the listing and continues from where its pass stopped, within what is left of the run's budget: the envelope cap, and the page cap less the pages listed before the stop's page (that page is listed again), so skips stay within `:max-pages`, except that a page with nothing left after the skip lets the run list one more. The envelope cap is one budget for the whole command, and the failed read spends one envelope of it. When a skip finds no envelope budget left, the skip is recorded and deferred: the cursor keeps `:deferred-skips` and the next run hides those messages from its listing, so it starts past them. Deferred skips are kept until a run reads a message after them, so several skipped messages in a row move forward one read per run and never loop; a deferred message without IDs at the top of a page does not restart the pass at page one. An undecodable envelope listed again on the stop's page is counted once; one listed there for the first time stays visible. A message skipped before (for example, met again after a restart at page one) is skipped at once.
- **Record:** each skipped message is kept in the cursor's `:skipped-read-ids` until it is read, the collection is rebuilt, or the record expires. Coverage carries a running total per provider (`{:provider :proton :note "Unreadable messages skipped" :count 1}`), `:backfill-status` shows `:skipped-read-count`, and coverage stays incomplete while any remains, so reports stay partial history.
- **Expiry:** `:skipped-read-at` keeps when each message was first skipped (the run's clock; `:at` when given), and a re-skip of a still-recorded message keeps that first time. At the start of each `:fetch` or `:backfill`, records older than `:skipped-read-expiry-days` (30; exactly 30 days is not yet older) are dropped for the configured mailboxes, along with any deferred skip for the same message, in backfill and incremental passes alike. An expired record no longer counts toward `:skipped-read-count` or partial-history coverage; that run's coverage shows one note per provider, `{:provider :proton :note "Skipped reads expired" :count 1}`, which never keeps coverage incomplete on its own. If the message is met again, it is treated as new: any stuck count kept for it is dropped with the record, its failed reads count from one and the three-run rule applies again. Any positive day count works, however large; the comparison uses elapsed time and cannot overflow. A record without a time (written before expiry existed) is timed at the first run that loads it, so it expires 30 days later and is never dropped at once. Expiring records alone is not progress (`:advanced? false`); `:backfill-status` reports stored records as they are until the next run.
- **Progress:** `:advanced?` reports only reading progress; counting a stuck read or recording a skip is not progress.

Chunks hold `:backfill-chunk-size` messages per provider (1000 by default).

`backfill-cursors.example.edn` is only a synthetic schema example. Do not copy it into the repository or hand-edit a real cursor. The backfill command creates `${HERMES_HOME}/unanswered-email-follow-up/backfill-cursors.edn` by default with owner-only permissions and advances it atomically. A private `config.local.edn` can override that path for another Hermes home. Repeat `:backfill` or `:fetch` until every provider is complete.

Each persistent collection and cursor set is bound to a deterministic fingerprint of the configured provider IDs, mailboxes, query terms, and normalized, sorted own-addresses. Adding or removing a mailbox, changing query terms, or changing own addresses starts a new isolated collection and backfill lifecycle so retained message directions cannot go stale. Earlier fingerprint generations remain isolated and are not reclaimed into the current scan. A missing fingerprint resets the cursor lifecycle instead of adopting an old collection; the synthetic example shows the required fingerprint and collection binding. The one exception is the legacy fingerprint described under migration, which is adopted once.

Cursors store RFC Message-IDs and provider page tokens. The one mailbox-local ID they keep to resume is the provider's envelope ID of the last message read by an unfinished backfill or incremental pass, kept until the pass reads on, so the pass resumes right after it even when that message has no RFC Message-ID, and notices when deletions moved mail between pages. During backfill, a provider that refuses a stored page token restarts that mailbox at page one with a visible coverage error; an outage on the same token keeps the cursor for the next run. A backfill anchor that is no longer on its page also restarts the mailbox at page one, so no mail is skipped; re-read messages are deduplicated. A stored page token that now finds an empty last page (for example a numeric token past the end after deletions moved unread mail onto earlier pages) is not taken as completion: the mailbox restarts at page one once. If the fresh pass meets the same empty end again, as when a chunk ended exactly on the last full page, that end is accepted and the backfill completes, so the restart never loops. After the backfill finishes, a refused page token restarts only the incremental pass: the next fetch starts at page one, newest-first, and stops at the last processed message, while the finished backfill and its anchors stay.

Incremental fetches are newest-first and stop before `incremental-last-message-id`, retaining only messages newer than that cursor. A capped prefix checkpoints its newest successfully staged RFC message so the next fetch advances, and the next fetch resumes on the same page after the last envelope read (email-reader's `:after-envelope-id`). If the cursor is absent from the overlap, fetch reports a coverage error instead of silently completing. A page continuation that disappeared restarts the incremental pass at page one, dropping its pending checkpoint too, so a deleted message never becomes the new anchor. A refused page token (himalaya answers `page-token-invalid` on stdout) is recognized by Email Reader and never retried.

Runtime JSON mail is deleted after a successful disposable-generation state write. Persistent backfill history is retained for incremental scans. Runtime directories and files use owner-only POSIX permissions. Durable state stores bounded plain-text reply context, not full raw bodies.

State transitions hold JVM and inter-process locks. Each write fsyncs every byte of a unique same-directory tempfile before atomic replacement and directory sync; unsupported atomic moves fail without replacing the prior state. Reports remain pending until refreshed or explicitly acknowledged with a matching report ID.

See [SKILL.md](SKILL.md) for the sweep and cron procedure and [command.md](command.md) for exact commands.

## Develop

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --project-root "$PWD" --filenames "$PWD/src,$PWD/test"
```

Pure domain behavior lives under `logic/`. Filesystem, mail-reader, and output adapters live under `plugin/`; side-effecting functions and their callers end in `!`. Unit tests are offline, while integration tests cover the command flow through Email Reader with scripted command providers, real temporary state, durability, and architecture rules. Mutation testing uses `clj-mutate`; see [command.md](command.md).

All fixtures use synthetic identities. Contributions must preserve the read-only scan, no-send guarantee, ownership checks, privacy boundary, and Clojure layer separation.
