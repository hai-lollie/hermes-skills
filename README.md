# Hermes Skills

A collection of reusable skills for [Hermes Agent](https://hermes-agent.nousresearch.com/docs/), the open-source AI agent framework from Nous Research.

This repository mirrors Hermes's skills-directory layout. Each skill contains its own operating instructions, documentation, source code and tests, and can be installed independently.

## Available skills

| Skill | Path | Description |
| --- | --- | --- |
| [Package Tracker](shopping/package-tracker/README.md) | `shopping/package-tracker` | Reads shipping email through configured providers, extracts delivery updates with Clojure, deduplicates shipment state and delivers only new or changed notifications. |

## Repository layout

```text
.
├── README.md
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

Skill-specific commands and contribution notes live in each skill directory. Package Tracker includes unit and integration tests, linting, architecture checks and privacy guidance for its sanitized mail fixtures.

Keep private configuration, credentials, runtime mail, tracking state and generated caches outside version control. Preserve each skill's documented safety and privacy guarantees when contributing.
