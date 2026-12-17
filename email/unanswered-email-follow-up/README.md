# Unanswered Email Follow-up for Hermes Agent

A public-safe Hermes skill that finds older unanswered email threads with Clojure and prepares language-matching follow-up drafts. It never sends replies or modifies mail.

## What it does

- Searches complete conversations through credential-free MCP or external command descriptors
- Uses native thread IDs, RFC references, and a conservative subject/participant fallback
- Finds direct incoming requests and incoming responses to earlier outgoing messages
- Excludes newsletters, automated senders, malformed records, and messages inside the cutoff
- Produces a subject, one-line summary, and language-matching reply suggestion
- Keeps bounded plain-text drafting context and durable report state outside the source tree
- Supports Monday and Thursday 08:00 schedules in `America/Sao_Paulo`
- Stays silent when there are no matches

It does **not** send replies, mark seen, move mail, delete mail, or change flags.

## Requirements

- Hermes Agent
- Clojure CLI
- Authenticated mail connectors or custom command providers
- Babashka for integration fixture commands
- A private `own-addresses` list in provider configuration

## Install

Clone or copy this directory into the active Hermes skills directory:

```bash
cd ~/.hermes/skills/email/unanswered-email-follow-up
clojure -M:test
```

For another Hermes profile, install under that profile's `$HERMES_HOME` instead. Ask Hermes to reload skills, then use `/unanswered-email-follow-up`.

## Configure

`providers.edn` contains credential-free Gmail and Proton MCP descriptors. Authentication belongs to the connectors, never to this repository. `providers.command.example.edn` documents argv templates for custom command providers. Commands run directly without a shell and have bounded execution with process-tree cleanup.

Keep all personal configuration outside the repository. From the installed skill directory, create private overrides under `${HERMES_HOME}`:

```bash
export HERMES_HOME="${HERMES_HOME:-$HOME/.hermes}"
install -d -m 0700 "$HERMES_HOME/unanswered-email-follow-up"
install -m 0600 config.local.example.edn "$HERMES_HOME/unanswered-email-follow-up/config.local.edn"
install -m 0600 providers.edn "$HERMES_HOME/unanswered-email-follow-up/providers.local.edn"
# For command providers, copy providers.command.example.edn instead of providers.edn.
```

Before the first run, personalize both private files:

- Set `own-addresses` to every identity used for sending mail. A private provider file **replaces**, rather than merges with, `providers.edn`, so retain every provider descriptor you use. Fetch fails closed when the list is empty or blank. Empty provider lists, unknown types, and duplicate provider IDs are rejected so staging and coverage remain unambiguous.
- Review provider accounts, mailboxes, query terms, schedule, cutoff, locale paths, backfill chunk size, and incremental overlap. If you move locale files, update their paths too.
- Never commit private overrides, owner addresses, real cursor files, message bodies, or runtime state.

`config.edn` defines public defaults for the schedule, cutoff, locale files, and runtime paths:

```clojure
{:schedule {:timezone "America/Sao_Paulo"
            :weekdays [:monday :thursday]
            :times ["08:00"]}
 :lookback-days 90
 :unanswered-after-days 7
 :locale-files ["src/unanswered_email_follow_up/en_us.edn"
                "src/unanswered_email_follow_up/pt_br.edn"]
 :messages-dir "${HERMES_HOME}/unanswered-email-follow-up/messages"
 :state-file "${HERMES_HOME}/unanswered-email-follow-up/follow-ups.edn"
 :backfill-file "${HERMES_HOME}/unanswered-email-follow-up/backfill-cursors.edn"
 :backfill-chunk-size 200
 :incremental-overlap-days 30}
```

## Default MCP workflow

For the shipped MCP-only `providers.edn`, use bounded legacy staging. Fetch each generation, have Hermes write each provider's messages as an owner-only JSON array outside the repository, stage that array, acknowledge coverage, then scan and deliver:

```bash
CONFIG="$HERMES_HOME/unanswered-email-follow-up/config.local.edn"
PROVIDERS="$HERMES_HOME/unanswered-email-follow-up/providers.local.edn"
clojure -X:run :command :fetch :config "\"$CONFIG\"" :providers "\"$PROVIDERS\""
clojure -X:run :command :stage :config "\"$CONFIG\"" :providers "\"$PROVIDERS\"" :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :messages-file '"/path/to/mcp-messages.local.json"'
clojure -X:run :command :record-coverage :config "\"$CONFIG\"" :providers "\"$PROVIDERS\"" :provider-id :gmail :collection-id '"<collection-id-from-fetch>"' :errors []
clojure -X:run :command :scan :config "\"$CONFIG\"" :providers "\"$PROVIDERS\""
clojure -X:run :command :deliver :config "\"$CONFIG\""
```

Mixed command+MCP configurations also use this legacy bounded workflow; they are rejected by the command-only historical mode. MCP staging requires a `:mcp` descriptor, and coverage acknowledgement preserves the generation fingerprint. MCP coverage remains pending until explicitly acknowledged.

## Command-provider backfill

For command-only providers, repeat bounded oldest-history chunks and inspect progress:

```bash
clojure -X:run :command :backfill :config "\"$CONFIG\"" :providers "\"$PROVIDERS\""
clojure -X:run :command :backfill-status :config "\"$CONFIG\""
```

Do not scan after a partial chunk. `:scan` is refused until every configured command provider is complete. Only after completion, scan and deliver:

```bash
clojure -X:run :command :scan :config "\"$CONFIG\"" :providers "\"$PROVIDERS\""
clojure -X:run :command :deliver :config "\"$CONFIG\""
```

`backfill-cursors.example.edn` is only a synthetic schema example. Do not copy it into the repository or hand-edit a real cursor. The backfill command creates `${HERMES_HOME}/unanswered-email-follow-up/backfill-cursors.edn` by default with owner-only permissions and advances it atomically. A private `config.local.edn` can override that path for another Hermes home. Repeat `:backfill` or `:fetch` until every provider is complete.

Each persistent collection and cursor set is bound to a deterministic fingerprint of the effective provider IDs, mailboxes, command/MCP modes, query terms, and normalized, sorted own-addresses. Adding or removing a mailbox, changing a mode, changing query terms, or changing own addresses starts a new isolated collection and backfill lifecycle so retained message directions cannot go stale. Earlier fingerprint generations remain isolated and are not reclaimed into the current scan. A missing fingerprint resets the cursor lifecycle instead of adopting an old collection; the synthetic example shows the required fingerprint and collection binding.

Incremental fetches are newest-first and resume from `incremental-last-message-id`, retaining only messages newer than that cursor and stopping before older history. A capped prefix checkpoints its newest successfully staged RFC message so the next fetch advances. If the cursor is absent from the overlap, fetch reports a coverage error instead of silently completing.

Runtime JSON mail is deleted after a successful disposable-generation state write. Persistent backfill history is retained for incremental scans. Runtime directories and files use owner-only POSIX permissions. Durable state stores bounded plain-text reply context, not full raw bodies.

State transitions hold JVM and inter-process locks. Each write fsyncs every byte of a unique same-directory tempfile before atomic replacement and directory sync; unsupported atomic moves fail without replacing the prior state. Reports remain pending until refreshed or explicitly acknowledged with a matching report ID.

See [SKILL.md](SKILL.md) for the sweep and cron procedure and [command.md](command.md) for exact commands.

## Develop

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --project-root "$PWD" --filenames "$PWD/src,$PWD/test"
```

Pure domain behavior lives under `logic/`. Filesystem, subprocess, provider, and output adapters live under `plugin/`; side-effecting functions and their callers end in `!`. Unit tests are offline, while integration tests cover the command flow, real temporary state, durability, and architecture rules. Mutation testing uses `clj-mutate`; see [command.md](command.md).

All fixtures use synthetic identities. Contributions must preserve the read-only scan, no-send guarantee, ownership checks, privacy boundary, and Clojure layer separation.
