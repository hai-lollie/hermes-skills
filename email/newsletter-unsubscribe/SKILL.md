---
name: newsletter-unsubscribe
description: Use when finding frequent newsletters and reviewing unsubscribe or Trash choices.
---

# Newsletter Unsubscribe

Find senders with more than one newsletter inside a rolling seven-day window, then present a weekly approval report. Pure Clojure code lives in `logic/`; side effects and their callers use `!` names under `plugin/`.

## Safety and privacy

- Collection is read-only. Never mark seen, move, delete, flag or answer mail during a scan.
- A scheduled scan only proposes choices. Unsubscribe and Trash actions require a later explicit selection in the continuable report chat.
- Use only an HTTPS URL extracted from the selected message's `List-Unsubscribe` header or localized unsubscribe text. Never guess a URL or send a `mailto:` unsubscribe request.
- Stop and ask when an unsubscribe page requires login, CAPTCHA, multiple preference choices or an ambiguous confirmation.
- Trash only the exact approved message identities after revalidation. Never add newer matches silently; prefer Trash over permanent deletion and protect flagged mail.
- Do not print message bodies or recipient addresses in chat, cron reports or logs. Durable state contains only sender, subject, dates, provider identities and unsubscribe links.
- Runtime paths default outside the skill through `${HERMES_HOME}` in `config.edn`. Keep private overrides and runtime state outside the publishable tree.

## Run one weekly sweep

Read [command.md](command.md) before running commands. Run them from the skill directory.

1. Read `providers.edn`, using a private override when configured.
2. Fetch every `:command` provider with the documented `:fetch` command.
3. For every `:mcp` provider, call its configured search and read tools.
   - Search with `query: ["date:28d", "(unsubscribe or descadastrar or \"cancelar inscrição\" or \"cancelar assinatura\" or \"sair da lista\")"]`, `sort: "newest-first"`, `page-size: 50`.
   - Follow `nextPage` until exhausted, up to 500 envelopes per provider. If the cap is reached or a provider fails, report the coverage gap rather than claiming a complete sweep.
   - Treat hits as candidates only. Read each selected message immediately without changing flags.
   - Never reuse numeric IMAP IDs across sweeps or separate searches. Persist the RFC `messageId` when available.
   - Write one JSON file per message into the configured `messages-dir`:

     ```json
     {
       "provider": "gmail",
       "mailbox": "[Gmail]/All Mail",
       "envelope-id": "stable provider envelope ID",
       "message-id": "stable RFC message ID or null",
       "sent-at": "ISO-8601 date",
       "subject": "message subject",
       "from": {"name": "sender name or null", "email": "sender@example.invalid"},
       "headers": {"list-unsubscribe": "<https://example.invalid/leave>"},
       "body": "decoded text or HTML source"
     }
     ```

   - Omit recipients, raw headers, attachments and unrelated headers. The scan deduplicates repeated message IDs before measuring frequency.
4. Run the documented `:scan` command. It removes normalized JSON only after the locked, fsynced atomic state write succeeds; it never deletes source email.
5. Run `:deliver`. It prints the report without clearing the outbox. Return the report text as the regular cron chat response. Every campaign includes a durable opaque ID and every matched email appears under its sender.
6. Finish `[SILENT]` when no report or coverage failure exists. Do not run `:ack` merely because printing succeeded, and never perform an action in this scheduled run. An unacknowledged report and its campaign snapshots remain unchanged across later scans.

## Answer an approval selection

When the user replies in the attached report chat, their reply confirms delivery, so the operator may run `:ack` with the exact report ID printed at the top of that report. Load [references/approved-actions.md](references/approved-actions.md). Map every number to the opaque campaign ID printed in that report, perform only the selected actions, verify each result, then record it with `:resolve`. Never resolve against rendered sender or subject text alone, and never record an unverified action.

## Install or update the weekly cron

1. Run the documented `:schedules` command.
2. List existing newsletter jobs with `cronjob_manage(action="list")`. Edit matching jobs rather than duplicating them.
3. Create exactly one enabled job per returned schedule with `skills: ["newsletter-unsubscribe"]`, the returned expression and timezone, `catch_up: false`, `deliver: "origin"`, `failure_deliver: "inbox"`, `attach_to_session: true`, and `wrap_response: "off"`.
4. Use this prompt:

   > Run one newsletter-unsubscribe sweep exactly as defined in the loaded skill. Use read-only mail access. Return the generated approval report, or [SILENT] when there are no findings. Never unsubscribe, move or delete mail in this scheduled run.
5. List jobs again and verify names, schedules, timezone, attached-session setting and enabled state.

## Development

Use test-first changes. Unit tests live in `test/unit`; provider, filesystem, architecture and command-flow tests live in `test/integration`. See [command.md](command.md) for test, lint and mutation commands. Inspect every mutation survivor rather than weakening assertions.

Keep the README focused on open-source installation and use. Use synthetic addresses, message IDs and links in fixtures. Scan for private identifiers before publishing.
