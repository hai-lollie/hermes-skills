---
name: email-reader
description: Use when a skill must search or read mail, read-only.
---

# Email Reader

Provider-neutral, read-only mail access for other skills. Each provider is a config descriptor injected as an implementation of one protocol. Consumers name a provider ID and receive canonical messages plus visible coverage gaps. Pure message, payload and pagination rules live in `logic/`; himalaya, command, staged-MCP, process and file effects live in `plugin/`.

## Safety

- Read only. Never mark seen, flag, move, delete, answer or send. Reads never pass `--seen`.
- Commands run without a shell, in their own process group, within one deadline per call.
- Message content stays in private files: the staging directory is `0700` and every output is created `0600`, then moved into place atomically. Chat and cron reports get counts and gaps only, never subjects, addresses or bodies.
- A coverage gap is never dropped: caps, repeated page tokens, unsupported pagination, failed searches, unreadable envelopes and unreadable messages are all reported.

## Install and configure

Install this skill whenever you install a skill that requires it. They share code through `:local/root "../../email/email-reader"`, so it must sit at `email/email-reader` beside them under the skills directory.

1. `cp config.local.example.edn config.local.edn` in this directory, then keep only the providers the user has.
2. For `:himalaya` providers, check the account names with `himalaya account list` and the mailbox with `himalaya mailbox list --account <name>`.
3. Smoke-test each provider with a tiny read: `clojure -X:run :provider :<id> :query-terms '["date:1d"]' :max-envelopes 2`. Report only the printed counts and gaps, then delete the printed `:output` file.

Provider types:

| `:type` | Reads through | Notes |
| --- | --- | --- |
| `:himalaya` | the himalaya CLI, from Clojure | Main path; pages, reads and attachments. See [references/himalaya.md](references/himalaya.md). |
| `:mcp` | a file the agent staged from MCP tools | For accounts reachable only through MCP. See [references/mcp-staging.md](references/mcp-staging.md). |
| `:command` | argv templates | `{mailbox}`, `{query-terms}`, `{query}`, `{sort}`, `{page}`, `{page-token}`, `{message-id}`. No attachments. |

Provider quirks: [references/gmail.md](references/gmail.md), [references/proton-mail.md](references/proton-mail.md).

## Collect mail

From a skill's Clojure code (the usual path):

```clojure
(require '[email-reader.plugin.config :as reader-config]
         '[email-reader.plugin.mailbox :as mailbox])

(let [settings (reader-config/settings! "<skills>/email/email-reader/config.edn")
      {:keys [descriptor provider]} (reader-config/configured-provider settings :proton)]
  (mailbox/collect! provider descriptor {:query-terms ["subject:nfe" "date:30d"]
                                         :max-envelopes 500 :max-pages 100}))
```

`collect!` answers `{:messages [...] :gaps [...] :resume ... :history-exhausted? ...}`. To continue a capped collection, pass `:page` and `:after-envelope-id` from `:resume`. `email-reader.plugin.provider/attachment-bytes` reads one attachment by part ID.

From the agent or a shell, run [command.md](command.md)'s `collect` command. It prints a summary and writes the collection to a private file.

## Canonical message

`:provider`, `:mailbox`, `:envelope-id`, `:message-id`, `:thread-id`, `:in-reply-to`, `:references`, `:sent-at` (ISO instant or nil), `:from` (one address), `:to`, `:cc`, `:subject`, `:headers` (lower-case hyphenated names, address headers excluded), `:flags`, `:has-attachment`, `:text`, `:html`, `:body`, and `:parts` (`:id`, `:role`, `:mime`, `:filename`, `:size`). Consumers choose their own body (HTML first, text first...) and privacy projection.

## Consumer boundary

Queries, caps, lookbacks, state, cursors and anchors belong to the consuming skill. Schedules belong to cron. A cron job for a consumer must list `email-reader` in its `skills`, next to the consumer.

## Development

TDD, with unit tests in `test/unit` and integration flows in `test/integration`. Flows use a stand-in himalaya script and delete their temp directories. See [command.md](command.md) for test, lint and mutation commands. Fixtures use synthetic identifiers only.
