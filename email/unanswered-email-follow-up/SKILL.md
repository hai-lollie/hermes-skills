---
name: unanswered-email-follow-up
description: Use when finding older unanswered email threads and drafting follow-up replies.
---

# Unanswered Email Follow-up

Find complete threads whose latest message is an incoming request older than the configured cutoff, then prepare subject, one-line summary, and a reply suggestion in the email language. Never send a reply.

Pure Clojure code lives in `logic/`; side effects and their callers use `!` names under `plugin/`.

## Requires

The [`email-reader`](../email-reader/SKILL.md) skill, installed at `email/email-reader` beside this skill. Load it together with this skill. If `clojure` reports `Local lib email-reader/email-reader not found`, install email-reader first, following its SKILL.md. All mail is read through it: `:mail` in `config.edn` names the email-reader provider IDs to read (set them in the gitignored `config.local.edn`), the query terms, the lookback, and the envelope and page budgets.

## Safety and privacy

- Collection is read-only. Never mark seen, move, delete, flag, answer, or send mail.
- Configure at least one `own-addresses` value in the private `config.local.edn`. Fetch fails closed when it is empty, so sent mail cannot be mistaken for an incoming request. Direction is computed from `own-addresses`, never from message content.
- Group by native thread ID, RFC references, then normalized subject plus participants. The latest valid message decides whether the thread is answered. The owner's message with a missing or unreadable date, or the same time as the request, counts as the answer unless a dated copy, or the reply headers of mail sent no later than the request, show that it came first.
- Include a direct incoming question or request, and include an incoming response to an earlier outgoing message even without a question mark.
- Exclude newsletters, automated senders, malformed records, future dates, and messages inside the cutoff. `:unanswered-after-days` defaults to `7`.
- The printed report shows only candidates whose latest message is within `:report-max-age-days` (365 by default; `nil` shows all). When `:hidden-older-count` is positive, mention how many older candidates were left out; they are hidden, not resolved.
- Do not print message bodies or recipient addresses in chat, cron reports, or logs. Persist only bounded plain-text reply context outside the publishable tree.
- Runtime paths default outside the skill through `${HERMES_HOME}` in `config.edn`. Keep personal addresses, private overrides, and runtime state out of the repository.
- Reply suggestions are composed from thread context, never canned commitments. A nil `:reply-suggestion` requires the agent to write a tailored draft.
- Pending and delivered reports use opaque thread IDs and exclude sender, recipient, and raw latest-message fields, including when migrating older state.
- Fetch persists provider and envelope errors as coverage metadata. An incomplete sweep preserves prior candidates and produces a visible coverage report, even with zero candidates; it never clears the previous report as though complete.

## Run one follow-up sweep

Read [command.md](command.md) before running commands. Run them from the skill directory; `config.local.edn` beside `config.edn` is merged in automatically.

1. Run `:fetch` once. It reads every configured non-MCP provider through email-reader, read-only. While the backfill is incomplete it processes one bounded oldest-first chunk per provider instead (see [command.md](command.md)); after that it reads only mail newer than each mailbox's cursor. Check the printed `:errors`: any entry means the sweep is incomplete, so report it rather than claiming a complete sweep. A `Backfill page token past the end; restarting at page one once` note is expected after deletions: the backfill re-reads that mailbox from page one (duplicates are skipped) and finishes on later runs. `:notes` (for example `Undecodable envelopes skipped` with a count) are not failures: the cursor moved past those envelopes, but say they were skipped. The count is a running total that stays until those envelopes are read, so it can appear on every run, including after the backfill finished. `Read failed; the next run resumes at it` means a message could not be read (a failed mail command is retried first, but a timeout or an invalid reply is not, so it may have been tried once): its pass stopped there and the next run tries it again, so say that reading is behind by that message, not that it was skipped. `Retried message moved; restarting at page one` means a deletion moved that message, so the mailbox re-reads from page one; `Failed message has no ID; restarting at page one` means the failed message could not be named, so the mailbox re-reads from page one rather than guess; `Incremental checkpoint no longer found; the pass completed on the history read` means the last checkpoint was deleted and the pass finished on what it read. None of these loses mail. `Unreadable messages skipped` with a count means a message failed to read on 3 runs in a row (`:stuck-read-skip-after-runs`), so reading moved past it: say how many were skipped and that the history stays partial until they are read or the skip expires (`:skipped-read-expiry-days`, 30 by default); it is not an outage. `Skipped reads expired` with a count means that many skips were older than the expiry and were dropped, so those messages will be tried again if met; it does not make the history partial.
2. For every provider listed under `:mcp-providers` (an email-reader `:mcp` provider), stage its mail with MCP tools:
   - Follow steps 1 to 4 of email-reader's [references/mcp-staging.md](../email-reader/references/mcp-staging.md), but skip its step 5. Search the provider's mailbox with the query terms `["date:<lookback-days>d" ...query-terms]` from `:mail` in `config.edn` (never hardcode the date), `sort` newest-first, and stop at `:mail :max-envelopes` envelopes.
   - Himalaya MCP rejects `in:trash`, `in:spam`, and `in:drafts` because `in:` is not a supported query field. Do not retry that syntax. Exclude Trash and Spam through verified mailbox selection; if the connector cannot exclude them, report it as a coverage gap rather than silently including them.
   - Run this skill's `:stage` with the provider ID, the collection ID printed by `:fetch`, and `:staged-file`. It holds the state lock, rejects stale generations and providers that are not pending in the collection, reads the file through email-reader, appends the messages, records the provider's coverage (every gap, including a reached cap, stays visible), and deletes the file on success and failure. Only `:stage` deletes a staged file. If the file could not be read at all, the provider stays pending: stage a corrected file with the same collection ID. Never hand-write files into the generation directory.
   - When the MCP tools fail before anything can be staged, run `:record-coverage` for that provider with a sanitized error vector instead. Until each MCP provider is staged or recorded, scan and deliver remain visibly incomplete.
   - Never reuse numeric IMAP IDs yourself across sweeps or separate searches. Cursors and deduplication use RFC Message-IDs; the only envelope ID a cursor keeps to resume is the last message read by an unfinished pass over the same mailbox, and envelope IDs stay scoped by provider and mailbox.
3. Run `:scan`. It writes state under JVM and inter-process locks using owner-only files and complete fsynced atomic replacement, then deletes transient JSON only after success.
4. Run `:deliver`. It prints the pending report as EDN without acknowledging transport delivery. If it is empty, finish `[SILENT]`. A coverage-only report with zero candidates is not empty: report the provider failures and do not claim a complete empty sweep. Whenever coverage is incomplete, label every preserved candidate as not revalidated, even when candidates exist; an owner reply may have made it stale. A report with `:partial-history? true` comes from coverage that is incomplete without failures: a backfill still in progress (`:coverage :backfill`) or envelopes still skipped (`:coverage :notes`). Say so first, with each provider's processed count or skipped total, label candidates with `:carried-over? true` as not revalidated, and note that a reply further on in unread history may still answer any candidate.
5. Read the owner-only durable state directly when drafting from private `:reply-context`; never print that field. The delivered report intentionally contains only opaque thread IDs, subject, summary, language, and public coverage summaries. Compose each reply from the private context and matching locale, without canned commitments.
   - Present only threads where a reply would be useful. When the appropriate suggestion is **no reply needed**, omit the candidate entirely rather than listing it with a canned no-reply note. This includes automated notices, newsletters, receipts, security alerts, order updates, marketing, surveys, and expired codes. Never invent a reason to reply merely to include an item.
   - The subject and a one-line summary in the email language.
   - A concise reply suggestion in the email language, tailored to the thread and free of invented commitments.
   - Acknowledge lateness briefly when the cutoff was exceeded. Use a polite, professional register when the relationship is unknown; never invent intimacy or commitments.
   - Use only verified, thread-relevant evidence. Omit unknown facts and never assume interest, a meeting, a purchase, or another commitment. When intent is unclear, provide a neutral draft with a targeted question.
   - Owner-specific drafting preferences, memory, and calibration belong in an external private overlay outside this repository. This public skill intentionally contains none; never send or modify mail automatically.
6. Return the formatted follow-up chat. If every candidate was omitted, finish `[SILENT]` only when coverage is complete and `:hidden-older-count` is absent or zero; otherwise report the coverage gap or the number of older candidates left out. Leave the report pending until the next scheduled refresh or an explicit `:ack` with the exact report ID after confirmed delivery. Do not send the suggested reply.

## Install or update the cron schedules

1. Run `:schedules`. It reads weekdays, times and timezone from the config; the default is Monday and Thursday at 08:00. When it is refused with `:invalid-timezone`, ask the user for their timezone and set `:schedule :timezone` in `config.local.edn`: never guess it.
2. List existing follow-up jobs with `cronjob_manage(action="list")`. Edit matching jobs rather than duplicating them.
3. Create one enabled job per returned schedule with `skills: ["email-reader", "unanswered-email-follow-up"]` (email-reader must load too, since every read goes through it), the returned expression and timezone, `catch_up: false`, `deliver: "origin"`, `failure_deliver: "inbox"`, `attach_to_session: true`, and `wrap_response: "off"`.
4. Use this prompt:

   > Run one unanswered-email-follow-up sweep exactly as defined in the loaded skill. Use read-only mail access. Present only threads where a reply would be useful, and omit every candidate whose appropriate suggestion is no reply needed. Return each remaining subject with a one-line summary and language-matching reply suggestion. Return [SILENT] only when there are no actionable candidates, coverage is complete and no older candidates were hidden. Coverage gaps and the hidden older count remain visible. Never send replies or modify mail.
5. List jobs again and verify names, schedules, timezone, attached-session setting, and enabled state.

## Development

Use test-first changes and run mutation tests for every changed Clojure source before declaring a phase green. Inspect every survivor and every timeout rather than weakening assertions. Unit tests live in `test/unit`; mail-reader, filesystem, architecture, durability, and command-flow tests live in `test/integration`. See [command.md](command.md).

Use synthetic addresses, message IDs, and bodies in fixtures. Scan for private identifiers before publishing.
