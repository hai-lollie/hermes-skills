---
name: email-reader
description: Use when a skill must search or read mail.
---

# Email Reader

Provider-neutral, read-only mail access for other skills. Each provider is a config descriptor injected as an implementation of one protocol. Consumers name a provider ID and receive canonical messages plus visible coverage gaps. Pure message, payload and pagination rules live in `logic/`; himalaya, command, staged-MCP, process and file effects live in `plugin/`.

## Safety

- Searching and reading are read-only: reads never pass `--seen`, and nothing is moved, deleted, answered or sent.
- There is one write, `email-reader.plugin.provider/mark-read!`, which only adds the seen flag. A consumer calls it only when its owner opted in through that skill's config. `:himalaya` providers offer it (check `(satisfies? provider/MailMarker provider)`); it re-reads the envelope first and refuses an id that now holds another message, or a message it cannot name on both sides. The check and the flag are two calls, made back to back.
- Commands run without a shell, in their own process group, within one deadline per call.
- Message content stays in private files: the staging directory is `0700` and every output is created `0600`, then moved into place atomically. Chat and cron reports get counts and gaps only, never subjects, addresses or bodies.
- A coverage gap is never dropped: caps, repeated page tokens, unsupported pagination, failed searches, unreadable envelopes and unreadable messages are all reported.

## Install and configure

Skills that read mail are being migrated to this reader one by one. A migrated skill declares it under **Requires** in its README and depends on it through `:local/root "../../email/email-reader"`, so this skill must sit at `email/email-reader` beside it under the skills directory.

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

`:retry` in `config.edn` reruns failed `:himalaya` and `:command` calls with exponential backoff (4 attempts, 2/4/8 s waits, capped at 30 s by default). Only non-zero command exits are retried; payload refusals, refused page tokens and timeouts are final. Lower the attempts in `config.local.edn` rather than adding sleeps around reads.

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

`collect!` answers `{:messages [...] :gaps [...] :resume ... :anchor-reached? ... :history-exhausted? ...}`. To continue a capped collection, merge `:resume` into the next call's options: its `:page-token`, `:after-envelope-id` and `:after-message-id` are option names (`:page-complete?` is informational). Merge all three, nil values included, so no earlier position stays behind. A collection capped at the end of a page resumes after that page's last envelope, so its page is listed once more: envelopes that deletions moved onto it are read, and a `:resume-anchor-missing` gap says that the last envelope is no longer on that page (deleted or moved). The page counts towards `:max-pages`, but one more page is always read when nothing was left on it. Only a full page whose last envelope has no unique ID, or a page without envelopes, resumes at the next page's token.

Options for consumers that keep their own cursor (see [command.md](command.md) for details):
- `:sort` (`:newest-first` or `:oldest-first`). Staged `:mcp` providers keep the order the agent staged, so request that order when staging.
- `:after-message-id`: resume after an RFC Message-ID on the first page read. Together with `:after-envelope-id` it checks that envelope: one listed with another Message-ID counts as missing, so a renumbered mailbox never resumes at the wrong message.
- `:until-message-id`: stop before an RFC Message-ID on any page, answering `:anchor-reached? true`. When history ends first, a `:stop-anchor-missing` gap says the anchor is gone (deleted, moved, or outside the query window). Every listed message was still read, so nothing is lost, but some were processed before: deduplicate by Message-ID.
- A `:search-failed` gap for a given `:page-token` carries `:page-token-rejected? true` when the provider refused the token itself (himalaya's `page-token-invalid` code, or a `:command` provider's output naming a bad page token), so the consumer can restart at page one.
- A staged `:mcp` provider reads and checks its staged file once, on first use, then answers every page and read from that snapshot.
- `:stop-at-unreadable? true` (default off): stop reading at the first message whose read fails, for consumers that advance a cursor in listing order. A failed mail command is retried first; a timeout or an invalid reply is not, so the stop can follow a single attempt. The answer then has `:stopped-at-unreadable? true`, the messages read before it, that `:message-unreadable` gap, the other gaps that still hold (a later page's `:search-failed`, a `:stop-anchor-missing`, and the envelope-listing gaps of pages up to its page; a cap no longer applies), and a `:resume` at the failed envelope: its page with `:after-envelope-id` of the envelope read just before it, or its page from the top. A failure on the first envelope (or without a unique anchor on its page) keeps the starting point and returns no messages. Later envelopes stay unread.

The consumer stores the anchors; the reader only honours them. `email-reader.plugin.provider/attachment-bytes` reads one attachment by part ID.

For a consumer skill's sweep over several providers, use `email-reader.plugin.sweep/read-providers!`. It takes `{:reader-config "<path>" :providers [:gmail :proton] :query-terms [...] :max-envelopes N}` plus `{:provider :id :staged-file "<path>"}` to read one staged MCP provider. It answers `{:messages [...] :errors [...] :coverage [...] :awaiting-staging [ids]}`. `:coverage` holds reached caps and a resume anchor that is no longer on its page, which limit coverage without losing mail. Every other gap is an error under `:errors`: failed searches, unlistable envelopes, unreadable messages, repeated page tokens, unsupported pagination, a resume that cannot continue, staged mail that could not be deleted, or no providers configured. It also:
- It isolates each provider's failure as a `:search-failed` gap.
- It lists `:mcp` providers under `:awaiting-staging` instead of reading them.
- It reports an empty provider list as the `:providers-not-configured` error.
- It deletes a staged file whatever the outcome, even when the reader config cannot be read, and reports `:staged-file-kept` if the file is still on disk. When the sweep itself fails and the file is kept, it throws `Mail sweep failed` with those `:gaps` in its data and the original failure as its cause.

`email-reader.logic.query/lookback-and-any-term` builds `["date:45d" "(a or \"b c\")"]` query terms.

From the agent or a shell, run [command.md](command.md)'s `collect` command. It prints a summary and writes the collection to a private file.

## Canonical message

`:provider`, `:mailbox`, `:envelope-id`, `:message-id`, `:thread-id`, `:in-reply-to`, `:references`, `:sent-at` (ISO instant or nil), `:from` (one address), `:to`, `:cc`, `:subject`, `:headers` (lower-case hyphenated names, address headers excluded), `:flags`, `:has-attachment`, `:text`, `:html`, `:body`, and `:parts` (`:id`, `:role`, `:mime`, `:filename`, `:size`). Consumers choose their own body (HTML first, text first...) and privacy projection.

## Consumer boundary

Queries, caps, lookbacks, state, cursors and anchors belong to the consuming skill. Schedules belong to cron. A cron job for a consumer must list `email-reader` in its `skills`, next to the consumer.

## Development

TDD, with unit tests in `test/unit` and integration flows in `test/integration`. Flows use a stand-in himalaya script and delete their temp directories. See [command.md](command.md) for test, lint and mutation commands. Fixtures use synthetic identifiers only.
