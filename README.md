# Hermes Skills

A collection of reusable skills for [Hermes Agent](https://hermes-agent.nousresearch.com/docs/), the open-source AI agent framework from Nous Research.

This repository mirrors Hermes's skills-directory layout. Each skill contains its own operating instructions, documentation, source code and tests. A skill that builds on another lists it under **Requires**: install both.

## Available skills

| Skill | Path | Requires | Description |
| --- | --- | --- | --- |
| [Email Reader](email/email-reader/README.md) | `email/email-reader` | | Searches and reads mail (marking as read only on opt-in) through injected providers (himalaya, staged MCP output, or any command), returning provider-neutral messages, resumable pagination and every coverage gap. |
| [Newsletter Unsubscribe](email/newsletter-unsubscribe/README.md) | `email/newsletter-unsubscribe` | Email Reader | Finds newsletter senders with Clojure using configurable lookback and rolling frequency windows, extracts verified unsubscribe links, and prepares an approval report for unsubscribe or Trash actions. |
| [Unanswered Email Follow-up](email/unanswered-email-follow-up/README.md) | `email/unanswered-email-follow-up` | Email Reader | Finds older unanswered email threads with transitive Clojure thread assembly, then prepares language-matching summaries and reply drafts without sending or modifying mail. |
| [Package Tracker](shopping/package-tracker/README.md) | `shopping/package-tracker` | Email Reader | Reads shipping email through Email Reader, extracts delivery updates with Clojure, deduplicates shipment state and delivers only new or changed notifications. |
| [Shopping Protocol](shopping/shopping-protocol/README.md) | `shopping/shopping-protocol` | **Proton Pass** | Sources and buys online safely: allowlisted HTTPS sites with verified certificates, volume-ranked sellers, Pix and card totals, configured cards and addresses, monthly caps and an explicit yes to the exact order before the final click. |
| [NFe Archiver](productivity/nfe-archiver/README.md) | `productivity/nfe-archiver` | Email Reader, **Proton Drive** Handler | Reads Brazilian fiscal PDFs from email, names and classifies them, and archives verified uploads with durable pending state. |
| [Obsidian](productivity/obsidian/README.md) | `productivity/obsidian` | | Reads, searches and edits Obsidian Markdown notes with configurable shared-memory pointers, validated note paths and privacy boundaries. |
| [Obsidian Knowledge](productivity/obsidian-knowledge/README.md) | `productivity/obsidian-knowledge` | | Indexes and searches any Obsidian-style Markdown vault with Clojure, incremental EDN persistence, ranked results and bidirectional wiki-link navigation. |
| [Proton Drive Handler](file-management/proton-drive-handler/README.md) | `file-management/proton-drive-handler` | **Proton Pass** (browser fallback) | Provides safe **Proton Drive** navigation, metadata, uploads, downloads, PDF reading, SHA-256 verification and configurable duplicate handling, through the Proton Drive CLI with a **Proton Pass** browser fallback. |
| [Proton Pass](security/proton-pass/README.md) | `security/proton-pass` | | Reads credentials from **Proton Pass** with an AI agent token, keeps the session alive and fills browser sign-in forms without secrets entering the transcript. |

Only the skills listed above are published in this repository. Other local Hermes skills are not part of the project.

## Install a skill

Clojure JVM is required to run almost all skills listed here.
You can review the code and skills before running them on your setup. No malicious injected code or instructions. I use them myself daily.

Clone this repository anywhere, then symlink each skill you want, and every skill it requires, into the same relative path under your active Hermes skills directory. The default skills directory is `~/.hermes/skills`. Skills that require another skill share its code through relative `:local/root` paths in `deps.edn`, so keep the repository's paths.

For example, on Linux or macOS:

```bash
git clone <repository-url> hermes-skills
cd hermes-skills
mkdir -p ~/.hermes/skills/email
ln -s "$PWD/email/email-reader" ~/.hermes/skills/email/email-reader
```

Ask Hermes to reload its skills. See each skill's `README.md` and `SKILL.md` for requirements, configuration and usage. For a non-default Hermes profile, install under that profile's Hermes home instead of `~/.hermes`.

Installing from the Hermes skills hub copies only a skill's `references/`, `templates/`, `scripts/`, `assets/` and `examples/` folders, never its Clojure `src/`, so use the clone-and-link install above.

All private data goes under `config.local.edn` outside the skill repo, so you never commit/have personal information.

## Development

Skill-specific commands and contribution notes live in each skill directory. Each published skill includes unit and integration tests, linting, architecture checks and privacy guidance for its sanitized fixtures.

Keep private configuration, credentials, runtime mail, tracking state and generated caches outside version control. Preserve each skill's documented safety and privacy guarantees when contributing.
