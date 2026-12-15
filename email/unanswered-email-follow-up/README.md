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

`providers.edn` contains credential-free Gmail and Proton MCP descriptors. Authentication belongs to the connectors, never to this repository. A private `*.local.edn` provider file **replaces**, rather than merges with, `providers.edn`. Copy the complete public file, then edit only its `own-addresses` values so both provider descriptors remain available. Fetch fails closed when the list is empty or contains only whitespace.

`providers.command.example.edn` documents argv templates for custom providers. Commands run directly without a shell and have bounded execution with process-tree cleanup.

`config.edn` defines the schedule, cutoff, locale files, and runtime paths:

```clojure
{:schedule {:timezone "America/Sao_Paulo"
            :weekdays [:monday :thursday]
            :times ["08:00"]}
 :lookback-days 90
 :unanswered-after-days 7
 :locale-files ["src/unanswered_email_follow_up/en_us.edn"
                "src/unanswered_email_follow_up/pt_br.edn"]
 :messages-dir "${HERMES_HOME}/unanswered-email-follow-up/messages"
 :state-file "${HERMES_HOME}/unanswered-email-follow-up/follow-ups.edn"}
```

Runtime JSON mail is deleted after a successful state write. Runtime directories and files use owner-only POSIX permissions. Durable state stores bounded plain-text reply context, not full raw bodies.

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
