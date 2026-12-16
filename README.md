# Hermes Skills

A collection of reusable skills for [Hermes Agent](https://hermes-agent.nousresearch.com/docs/), the open-source AI agent framework from Nous Research.

This repository mirrors Hermes's skills-directory layout. Each skill contains its own operating instructions, documentation, source code and tests, and can be installed independently.

## Available skills

| Skill | Path | Description |
| --- | --- | --- |
| [Package Tracker](shopping/package-tracker/README.md) | `shopping/package-tracker` | Reads shipping email through configured providers, extracts delivery updates with Clojure, deduplicates shipment state and delivers only new or changed notifications. |
| [Newsletter Unsubscribe](email/newsletter-unsubscribe/README.md) | `email/newsletter-unsubscribe` | Finds newsletter senders with Clojure using configurable lookback and rolling frequency windows, extracts verified unsubscribe links, and prepares an approval report for unsubscribe or Trash actions. |
| [Unanswered Email Follow-up](email/unanswered-email-follow-up/README.md) | `email/unanswered-email-follow-up` | Finds older unanswered email threads with transitive Clojure thread assembly, then prepares language-matching summaries and reply drafts without sending or modifying mail. |
| [NFe Archiver](productivity/nfe-archiver/README.md) | `productivity/nfe-archiver` | Reads Brazilian fiscal PDFs from email, names and classifies them, and archives verified uploads with durable pending state. |
| [Proton Drive Handler](file-management/proton-drive-handler/README.md) | `file-management/proton-drive-handler` | Provides safe Proton Drive navigation, metadata, uploads, downloads, PDF reading, SHA-256 verification and configurable duplicate handling, through the Proton Drive CLI with a Proton Pass browser fallback. |
| [Proton Pass](security/proton-pass/README.md) | `security/proton-pass` | Reads credentials from Proton Pass with an AI agent token, keeps the session alive and fills browser sign-in forms without secrets entering the transcript. |

## Repository layout

```text
.
├── README.md
├── email/
│   ├── newsletter-unsubscribe/
│   │   ├── SKILL.md
│   │   ├── README.md
│   │   ├── command.md
│   │   ├── config.edn
│   │   ├── providers.edn
│   │   ├── references/
│   │   ├── src/
│   │   └── test/
│   └── unanswered-email-follow-up/
│       ├── SKILL.md
│       ├── README.md
│       ├── command.md
│       ├── config.edn
│       ├── providers.edn
│       ├── src/
│       └── test/
└── shopping/
    └── package-tracker/
        ├── SKILL.md
        ├── README.md
        ├── command.md
        ├── config.edn
        ├── providers.edn
        ├── references/
        ├── src/
        └── test/
```

Only the skills listed above are published in this repository. Other local Hermes skills are not part of the project.

## Install a skill

Clone this repository anywhere, then copy or symlink the desired skill into the same relative path under your active Hermes skills directory. The default skills directory is `~/.hermes/skills`.

For example, using a symbolic link on Linux or macOS:

```bash
git clone <repository-url> hermes-skills
cd hermes-skills
mkdir -p ~/.hermes/skills/shopping
ln -s "$PWD/shopping/package-tracker" ~/.hermes/skills/shopping/package-tracker
```

Ask Hermes to reload its skills. See the selected skill's `README.md` and `SKILL.md` for requirements, configuration and usage. For a non-default Hermes profile, install under that profile's Hermes home instead of `~/.hermes`.

## Development

Skill-specific commands and contribution notes live in each skill directory. Each published skill includes unit and integration tests, linting, architecture checks and privacy guidance for its sanitized fixtures.

Keep private configuration, credentials, runtime mail, tracking state and generated caches outside version control. Preserve each skill's documented safety and privacy guarantees when contributing.
