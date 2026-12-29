# Newsletter Unsubscribe for Hermes Agent

A public-safe Hermes skill that finds frequent newsletter senders with Clojure and prepares a weekly unsubscribe-or-Trash approval report. Scheduled scans are read-only; actions happen only after an explicit reply in the attached report chat.

## What it does

- Searches Gmail, Proton Mail or any other mailbox read-only through the [Email Reader](../email-reader/README.md) skill
- Detects newsletters from the same sender using the configured rolling frequency window
- Extracts HTTPS unsubscribe links of up to 8192 characters from standard headers, HTML anchors and nearby plain text
- Injects English and Brazilian Portuguese patterns from `en_us.edn` and `pt_br.edn`
- Skips configured notification senders and bounded onboarding sequences
- Deduplicates provider copies and skips invalid dates; in one scan, a copy without a Message-ID joins the one at the same envelope with the same sender, date and subject
- Lists every matched email with its sender and subject
- Keeps durable campaign and outbox state outside the source tree
- Suppresses a sender only after a verified unsubscribe is recorded

It does **not** unsubscribe, move mail, send mail or change flags during collection or scheduled reporting.

## Requirements

- Hermes Agent
- Clojure CLI
- The [Email Reader](../email-reader/README.md) skill, installed at `email/email-reader` beside this skill, with at least one configured mail provider
- Babashka for the integration fixture commands

## Install

Clone the repository and link this skill **and Email Reader** into the active Hermes skills directory, keeping their relative paths (this skill reads mail through `:local/root "../email-reader"`):

```bash
git clone <repository-url> hermes-skills
cd hermes-skills
mkdir -p ~/.hermes/skills/email
ln -s "$PWD/email/email-reader" ~/.hermes/skills/email/email-reader
ln -s "$PWD/email/newsletter-unsubscribe" ~/.hermes/skills/email/newsletter-unsubscribe
cd ~/.hermes/skills/email/newsletter-unsubscribe
clojure -M:test
```

If `clojure` reports `Local lib email-reader/email-reader not found`, Email Reader is missing from that path.

For another Hermes profile, install under that profile's `$HERMES_HOME` instead. Ask Hermes to reload skills, then use `/newsletter-unsubscribe`.

## Configure

Mail providers are configured once, in Email Reader. This skill names the ones to read in the `:mail` section of `config.edn`; the public default reads none, so choose yours in the gitignored `config.local.edn` (`cp config.local.example.edn config.local.edn`, then for example `{:mail {:providers [:gmail :proton]}}`). `:mail` also holds the unsubscribe `:query-terms` and `:max-envelopes` per provider and sweep (500). Never add keys or passwords to this repository.

Set `{:schedule {:timezone "Area/City"}}` in `config.local.edn`, with your zone's IANA name. There is no default: without it, `:schedules` is refused. **Upgrading:** earlier versions shipped a timezone, so set yours before you reinstall the cron jobs. Installed jobs keep their own.

`config.edn` defines the Monday 09:00 schedule, locale files and runtime paths:

```clojure
{:schedule {:timezone nil ; required, set yours in config.local.edn
            :weekdays [:monday]
            :times ["09:00"]}
 :lookback-days 28
 :frequency-window-days 7
 :minimum-messages-per-window 2
 :excluded-senders #{}
 :onboarding-window-days 14
 :locale-files ["src/newsletter_unsubscribe/en_us.edn"
                "src/newsletter_unsubscribe/pt_br.edn"]
 :messages-dir "${HERMES_HOME}/newsletter-unsubscribe/messages"
 :state-file "${HERMES_HOME}/newsletter-unsubscribe/campaigns.edn"}
```

The default scan looks back 28 days and requires two messages inside a rolling seven-day window. Set `:minimum-messages-per-window` to `1` to list every newsletter inside the lookback, or change either window through a private config override. `:excluded-senders` skips exact canonical sender addresses, such as account alerts that carry unsubscribe wording. It is empty by default: name yours in `config.local.edn`. **Upgrading:** earlier versions skipped two senders by default, so add the ones you want skipped. `:onboarding-window-days` bounds the onboarding sequence suppressed after a localized Welcome or Get Started subject, without hiding later newsletters from that sender. HTTP-only unsubscribe links and links with embedded credentials are rejected; the scanner never upgrades a link's scheme.

Use private `*.local.edn` overrides for personal settings. Runtime JSON mail is deleted after a successful state write. Runtime directories and files use owner-only POSIX permissions. Durable state stores no mail bodies, recipients or attachments.

State transitions hold JVM and inter-process locks. Each write fsyncs every byte of a unique same-directory tempfile before an atomic replacement and directory sync; unsupported atomic moves fail without replacing the prior state. Reports and their campaign snapshots remain unchanged across rescans until explicit `:ack` with the matching report ID, never merely because printing succeeded. Newsletters that a rescan finds meanwhile are saved apart and enter the next report.

See [SKILL.md](SKILL.md) for the sweep and cron procedure, [command.md](command.md) for exact commands, and [references/approved-actions.md](references/approved-actions.md) for the approval boundary.

## Develop

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
```

Pure domain behavior lives under `logic/`. Filesystem, subprocess, provider and output adapters live under `plugin/`; side-effecting functions and their callers end in `!`. Unit tests are offline, while integration tests cover the command flow, real temporary state and architecture rules. Mutation testing uses `clj-mutate`; see [command.md](command.md).

All fixtures use synthetic identities. Contributions must preserve the read-only scan, explicit approval requirement, privacy boundary and Clojure layer separation.
