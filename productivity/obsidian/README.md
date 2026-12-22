# Obsidian

A filesystem-first Hermes skill for reading, searching, creating and editing Obsidian-style Markdown notes, with configurable shared-memory pointers and privacy boundaries.

## Requirements

- Linux or macOS
- Clojure CLI
- A directory of Markdown notes

## Install

Clone this repository, enter the clone, then link the skill and command while preserving the skill's relative path:

```bash
git clone <repository-url> hermes-skills
cd hermes-skills
mkdir -p ~/.hermes/skills/productivity
ln -s "$PWD/productivity/obsidian" ~/.hermes/skills/productivity/obsidian
mkdir -p ~/.local/bin
ln -s "$PWD/productivity/obsidian/scripts/obsidian" ~/.local/bin/obsidian
```

Ask Hermes to reload its skills. Keep `~/.local/bin` on `PATH` for the command wrapper.

## Configure

Shared memory means any compact Markdown context layer shared across agents or sessions, such as a team runbook, project index or operational notes. It is not tied to one personal setup.

Preserve an existing `config.local.edn`. Only create it from the template when absent:

```bash
if [ ! -f productivity/obsidian/config.local.edn ]; then
  cp productivity/obsidian/config.template.edn \
    productivity/obsidian/config.local.edn
fi
chmod 600 productivity/obsidian/config.local.edn
```

Replace the generic values in `config.local.edn`. Every environment-specific variable is in `config.template.edn`:

- `:vault` and `:shared-memory-root` are absolute roots.
- `:private-directories` lists vault-relative private subtrees.
- `:maps` connects keyword labels to topic-map notes.
- `:agent-access-note` and `:private-entry-note` point to discovery notes.

Local settings recursively override `config.edn`. `${HERMES_HOME}` expands in the two root settings, with `HOME` used to derive `~/.hermes` when needed. See `references/configuration.md` for validation rules and bootstrap environment variables.

## Use

```bash
obsidian validate-config
obsidian resolve "Maps/Home.md"
obsidian pointer "Example topic" "2026-12-21" "Maps/Home.md"
```

The pointer command prints:

```text
- Example topic | 2026-12-21 | Maps/Home.md
```

To preserve this three-field record, topics and paths containing `|` or line breaks are rejected.

The command validates configuration, resolves vault-relative note paths and formats pointers. It does not index note content. Use Hermes file tools for note reading and editing.

## Privacy

Tests and examples use only synthetic paths and fake data. The command never defaults to a personal vault. Private-directory names are configurable, and exact pointers remain available even when those directories are excluded from a derived index.

## Development

See `command.md`. The unit and integration suites use temporary synthetic files only.
