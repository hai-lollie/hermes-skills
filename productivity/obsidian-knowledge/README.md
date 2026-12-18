# Obsidian Knowledge

A vault-agnostic Clojure indexer and ranked local search command for Obsidian-style Markdown notes.

## Requirements

- Linux or macOS
- Clojure CLI
- An existing directory of Markdown notes

## Install

Clone this repository and link the skill into your Hermes skills directory, preserving its relative path:

```bash
mkdir -p ~/.hermes/skills/productivity
ln -s "$PWD/productivity/obsidian-knowledge" ~/.hermes/skills/productivity/obsidian-knowledge
mkdir -p ~/.local/bin
ln -s "$PWD/productivity/obsidian-knowledge/scripts/obsidian-knowledge" ~/.local/bin/obsidian-knowledge
```

Ask Hermes to reload its skills. Keep `~/.local/bin` on `PATH` for the command wrapper.

## Use

```bash
obsidian-knowledge --vault ~/Vault index
obsidian-knowledge --vault ~/Vault search "durable memory" --limit 5
obsidian-knowledge --vault ~/Vault search "decision" --type decision --tag architecture
obsidian-knowledge --vault ~/Vault show "Permanent/Example.md"
obsidian-knowledge --vault ~/Vault related "Permanent/Example.md"
obsidian-knowledge --vault ~/Vault stats
```

The vault can instead be supplied through `OBSIDIAN_VAULT`. By default, indexes live under `~/.local/state/obsidian-knowledge` and are keyed by the canonical vault path. Use `--index PATH` for an explicit location.

## Search model

The indexer extracts simple frontmatter properties, the first level-one heading, inline-list tags, wiki-link targets, the first summary paragraph and note text. It does not implement the complete YAML specification.

Search ranks exact identifiers, titles, tags and body terms, with optional type and tag filters. Results include relative paths and snippets. Reindex after note changes; search deliberately does not hide staleness by performing an implicit rebuild.

The EDN index is derived local state. Markdown remains the source of truth. SQLite full-text search is a possible later storage upgrade for larger vaults.

## Privacy

Index files contain note text and are written with owner-only permissions. The scanner skips dot directories. Do not place credentials, access tokens or private keys in indexed notes.

## Development

See `command.md`. Tests use only synthetic notes.
