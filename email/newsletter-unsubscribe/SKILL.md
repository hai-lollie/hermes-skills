---
name: newsletter-unsubscribe
description: Use when finding frequent newsletters and reviewing unsubscribe or Trash choices.
---

# Newsletter Unsubscribe

Find senders using the configured lookback and rolling frequency window, then present a weekly approval report. Pure Clojure code lives in `logic/`; side effects and their callers use `!` names under `plugin/`.

`config.edn` sets `:lookback-days 28`, `:frequency-window-days 7`, and `:minimum-messages-per-window 2`. Set the minimum to `1` to list every newsletter inside the lookback, or raise it to require more messages inside the rolling window.

`:excluded-senders` skips exact canonical sender addresses and is empty by default. When the user says a listed sender is a notification stream and not a newsletter, offer to add it to `config.local.edn`. `:onboarding-window-days 14` suppresses the bounded sequence started by a localized Welcome or Get Started subject while leaving later newsletters eligible. Locale maps define the onboarding subject patterns; extend personal exclusions through private configuration overrides.

## Requires

The [`email-reader`](../email-reader/SKILL.md) skill, installed at `email/email-reader` beside this skill. Load it together with this skill. If `clojure` reports `Local lib email-reader/email-reader not found`, install email-reader first, following its SKILL.md. `:mail` in `config.edn` names the email-reader provider IDs to read (set them in the gitignored `config.local.edn`), the unsubscribe `:query-terms`, and `:max-envelopes` per provider (500).

## Safety and privacy

- Collection is read-only. Never mark seen, move, delete, flag or answer mail during a scan.
- A scheduled scan only proposes choices. Unsubscribe and Trash actions require a later explicit selection in the continuable report chat.
- Use only an HTTPS URL extracted from the selected message's `List-Unsubscribe` header or localized unsubscribe text. Never guess a URL or send a `mailto:` request automatically. The separately approved Proton reply fallback is documented below.
- Stop and ask when an unsubscribe page requires login, CAPTCHA, multiple preference choices or an ambiguous confirmation.
- Trash only the exact approved message identities after revalidation. Never add newer matches silently; prefer Trash over permanent deletion and protect flagged mail.
- Do not print message bodies or recipient addresses in chat, cron reports or logs. Durable state contains only sender, subject, dates, provider identities and unsubscribe links.
- Runtime paths default outside the skill through `${HERMES_HOME}` in `config.edn`. Keep private overrides and runtime state outside the publishable tree.

## Run one weekly sweep

Read [command.md](command.md) before running commands. Run them from the skill directory.

1. Run the documented `:fetch` command. It searches every configured provider through email-reader, read-only, for mail from the last `:lookback-days` matching any unsubscribe term, newest first, up to `:max-envelopes` per provider. It writes owner-only normalized JSON into `messages-dir` (identities, sender, subject, list headers, body; never recipients or raw headers).
2. Check the printed summary. Any entry in `:errors` (unread mail) or `:coverage` (a cap was reached) means the sweep is incomplete: report it rather than claiming a complete sweep.
3. For every provider in `:awaiting-staging` (an `:mcp` provider), follow steps 1 to 4 of email-reader's [references/mcp-staging.md](../email-reader/references/mcp-staging.md) with the same query and cap, but skip its step 5: instead run this skill's `:fetch` with `:provider` and `:staged-file`, which reads and then deletes the file and adds its messages to the ones already fetched. Treat search hits as candidates only; the scan reads each message.
4. Run the documented `:scan` command. It removes normalized JSON only after the locked, fsynced atomic state write succeeds; it never deletes source email.
5. Run `:deliver`. It prints the report without clearing the outbox. Return the report text as the regular cron chat response. Every campaign includes a durable opaque ID and every matched email appears under its sender.
6. Finish `[SILENT]` when no report or coverage failure exists. Do not run `:ack` merely because printing succeeded, and never perform an action in this scheduled run. An unacknowledged report and its campaign snapshots remain unchanged across later scans; what those scans find waits for the next report, and `:deliver` adds one line with the number of waiting senders.

## Answer an approval selection

When the user replies in the attached report chat, their reply confirms delivery. Load [references/approved-actions.md](references/approved-actions.md) and retain the matching report snapshot through `:pending`. Map every number to the opaque campaign ID printed in that report, perform only the selected actions, verify each result, and record it with `:resolve`. Keep the report pending throughout verification. Only after every selected action is resolved and each result was reported in the chat, run `:ack` with the exact report ID printed at the top; when the chat delivers only the final response of a turn, that means the next turn, as the reference explains. Never resolve against rendered sender or subject text alone, and never record an unverified action.

## Install or update the weekly cron

1. Run the documented `:schedules` command. When it is refused with `:invalid-timezone`, ask the user for their timezone and set `:schedule :timezone` in `config.local.edn`: never guess it.
2. List existing newsletter jobs with `cronjob_manage(action="list")`. Edit matching jobs rather than duplicating them.
3. Create exactly one enabled job per returned schedule with `skills: ["email-reader", "newsletter-unsubscribe"]`, the returned expression and timezone, `catch_up: false`, `deliver: "origin"`, `failure_deliver: "inbox"`, `attach_to_session: true`, and `wrap_response: "off"`.
4. Use this prompt:

   > Run one newsletter-unsubscribe sweep exactly as defined in the loaded skill. Use read-only mail access. Return the generated approval report, or [SILENT] when there are no findings. Never unsubscribe, move or delete mail in this scheduled run.
5. List jobs again and verify names, schedules, timezone, attached-session setting and enabled state.

## Development

Use test-first changes. Unit tests live in `test/unit`; provider, filesystem, architecture and command-flow tests live in `test/integration`. See [command.md](command.md) for test, lint and mutation commands. Inspect every mutation survivor rather than weakening assertions.

Keep the README focused on open-source installation and use. Use synthetic addresses, message IDs and links in fixtures. Scan for private identifiers before publishing.
