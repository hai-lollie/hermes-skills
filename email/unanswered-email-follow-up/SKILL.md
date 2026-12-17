---
name: unanswered-email-follow-up
description: Use when finding older unanswered email threads and drafting follow-up replies.
---

# Unanswered Email Follow-up

Find complete threads whose latest message is an incoming request older than the configured cutoff, then prepare subject, one-line summary, and a reply suggestion in the email language. Never send a reply.

Pure Clojure code lives in `logic/`; side effects and their callers use `!` names under `plugin/`.

## Safety and privacy

- Collection is read-only. Never mark seen, move, delete, flag, answer, or send mail.
- Configure at least one `own-addresses` value in a private provider file. Fetch fails closed when it is empty, so sent mail cannot be mistaken for an incoming request.
- Group by native thread ID, RFC references, then normalized subject plus participants. The latest valid message decides whether the thread is answered.
- Include a direct incoming question or request, and include an incoming response to an earlier outgoing message even without a question mark.
- Exclude newsletters, automated senders, malformed records, future dates, and messages inside the cutoff. `:unanswered-after-days` defaults to `7`.
- Do not print message bodies or recipient addresses in chat, cron reports, or logs. Persist only bounded plain-text reply context outside the publishable tree.
- Runtime paths default outside the skill through `${HERMES_HOME}` in `config.edn`. Keep personal addresses, private overrides, and runtime state out of the repository.
- Reply suggestions are composed from thread context, never canned commitments. A nil `:reply-suggestion` requires the agent to write a tailored draft.
- Pending and delivered reports use opaque thread IDs and exclude sender, recipient, and raw latest-message fields, including when migrating older state.
- Fetch persists provider and envelope errors as coverage metadata. An incomplete sweep preserves prior candidates and produces a visible coverage report, even with zero candidates; it never clears the previous report as though complete.

## Run one follow-up sweep

Read [command.md](command.md) before running commands. Run them from the skill directory.

1. Read `providers.edn`, using a private override with `own-addresses` configured.
2. Run `:fetch` once to collect command-backed providers and initialize every MCP provider as pending coverage.
3. For every `:mcp` provider, call its configured search and read tools.
   - Search with `query: ["date:<lookback-days>d" "-is:draft"]`, `sort: "newest-first"`, `page-size: 50`, deriving the date filter from `config.edn` instead of hardcoding it. Exclude Trash and Spam through verified mailbox selection or provider-supported filters before staging; if the connector cannot exclude them, record a coverage gap rather than silently including them.
   - Himalaya 3 MCP rejects `in:trash`, `in:spam`, and `in:drafts` because `in:` is not a supported query field. Do not retry that syntax or drop the exclusions silently.
   - Follow `nextPage` until exhausted, up to 500 envelopes per provider. If the cap is reached or a provider fails, report the coverage gap rather than claiming a complete sweep.
   - Write each provider's message array to a private file, then call `:stage` with the same private provider file used by `:fetch`, the provider ID, current collection ID, and `:messages-file`. Staging holds the state lock, rejects stale generations, normalizes messages, appends them, and removes the private input file on both success and failure. Only after every provider has staged successfully, call `:record-coverage`; use `:errors []` only after complete collection, otherwise supply sanitized errors, including pagination caps. Until this command runs, scan and deliver remain visibly incomplete.
   - Treat hits as candidates only. Read each selected message immediately without changing flags. Search by subject again when needed to complete an older thread, including Sent mail.
   - Never reuse numeric IMAP IDs across sweeps or separate searches. Persist the RFC `messageId` when available and keep envelope IDs scoped by provider and mailbox.
   - Secure the private input file before writing any body:

     ```bash
     umask 077
     install -m 0600 /dev/null /path/to/mcp-messages.local.json
     ```

     Write the provider's message array into that file, then call `:stage`. The command owns generation-directory writes and cleanup; never hand-write `000000.json` or other files into the generation directory.
   - Write one JSON object per message with this shape:

     ```json
     {
       "provider": "gmail",
       "mailbox": "[Gmail]/All Mail",
       "envelope-id": "stable provider envelope ID",
       "message-id": "stable RFC message ID or null",
       "thread-id": "native thread ID or null",
       "references": ["<root@example.invalid>"],
       "in-reply-to": ["<parent@example.invalid>"],
       "sent-at": "ISO-8601 date",
       "direction": "incoming",
       "from": {"name": "sender name or null", "email": "sender@example.invalid"},
       "to": [{"name": "recipient name or null", "email": "owner@example.invalid"}],
       "cc": [],
       "subject": "message subject",
       "headers": {"list-unsubscribe": "<https://example.invalid/leave>"},
       "flags": [],
       "body": "decoded text or HTML source"
     }
     ```

   - Omit raw headers, attachments, and unrelated headers. Direction is computed from `own-addresses`, never from message content.
4. Run `:scan`. It writes state under JVM and inter-process locks using owner-only files and complete fsynced atomic replacement, then deletes transient JSON only after success.
5. Run `:deliver`. It prints the pending report as EDN without acknowledging transport delivery. If it is empty, finish `[SILENT]`. A coverage-only report with zero candidates is not empty: report the provider failures and do not claim a complete empty sweep. Whenever coverage is incomplete, label every preserved candidate as not revalidated, even when candidates exist; an owner reply may have made it stale.
6. Read the owner-only durable state directly when drafting from private `:reply-context`; never print that field. The delivered report intentionally contains only opaque thread IDs, subject, summary, language, and public coverage summaries. Compose each reply from the private context and matching locale, without canned commitments.
   - The subject and a one-line summary in the email language.
   - A concise reply suggestion in the email language, tailored to the thread and free of invented commitments.
   - Acknowledge lateness briefly when the cutoff was exceeded. Use a polite, professional register when the relationship is unknown; never invent intimacy or commitments.
   - Use only verified, thread-relevant evidence. Omit unknown facts and never assume interest, a meeting, a purchase, or another commitment. When intent is unclear, provide a neutral draft with a targeted question.
   - Owner-specific drafting preferences, memory, and calibration belong in an external private overlay outside this repository. This public skill intentionally contains none; never send or modify mail automatically.
7. Return the formatted follow-up chat. Leave the report pending until the next scheduled refresh or an explicit `:ack` with the exact report ID after confirmed delivery. Do not send the suggested reply.

## Install or update the cron schedules

1. Run `:schedules`. Read weekdays, times, and timezone from `config.edn`; the default is Monday and Thursday at 08:00 in `America/Sao_Paulo`, not a fixed requirement in the operator text.
2. List existing follow-up jobs with `cronjob_manage(action="list")`. Edit matching jobs rather than duplicating them.
3. Create one enabled job per returned schedule with `skills: ["unanswered-email-follow-up"]`, the returned expression and timezone, `catch_up: false`, `deliver: "origin"`, `failure_deliver: "inbox"`, `attach_to_session: true`, and `wrap_response: "off"`.
4. Use this prompt:

   > Run one unanswered-email-follow-up sweep exactly as defined in the loaded skill. Use read-only mail access. Return each subject with a one-line summary and language-matching reply suggestion, or [SILENT] when there are no matches. Never send replies or modify mail.
5. List jobs again and verify names, schedules, timezone, attached-session setting, and enabled state.

## Development

Use test-first changes and run mutation tests for every changed Clojure source before declaring a phase green. Inspect every survivor and every timeout rather than weakening assertions. Unit tests live in `test/unit`; provider, filesystem, architecture, durability, and command-flow tests live in `test/integration`. See [command.md](command.md).

Use synthetic addresses, message IDs, and bodies in fixtures. Scan for private identifiers before publishing.
