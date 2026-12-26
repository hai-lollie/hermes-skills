---
name: obsidian-knowledge
description: Use when indexing and searching an Obsidian Markdown vault.
version: "1.0.0"
author: hai-lollie
license: MIT
metadata:
  hermes:
    tags: [obsidian, clojure, search, knowledge]
    related_skills: []
---

# Obsidian Knowledge

## When to Use

Use when building or querying a fast local index over an Obsidian vault, or when retrieving a small set of relevant Markdown notes for a task.

## Safety and ownership

Markdown files are canonical. The EDN index is derived state and can be deleted or rebuilt at any time. Never treat an index hit as current truth without checking the note, its sources and its verification metadata.

The indexer reads only `.md` files, skips dot directories such as `.obsidian`, and writes the index outside the vault by default. A directory containing `.obsidian-knowledge-ignore` is excluded with its whole subtree. Do not index a vault containing secrets unless its storage and access controls are appropriate.

Verify exclusion by checking that no indexed note has a `:path` under the excluded directory and that distinctive private content is absent, not by forbidding every private path string: a general note can still contain an intentional wiki link to a private entry point. Probe with exact substring checks against the index contents, using a local script that prints only match counts and hashes, never the matched text: `search` prints paths and snippets, and a term-level search hit is not proof that a phrase was copied. When probing with lines taken from private notes, drop the wiki-link spans rather than skipping whole lines: a line that is only a shared link is a false positive, because private notes link to general notes, but private prose beside a link must still be probed.

## Commands

```bash
obsidian-knowledge --vault ~/Vault index
obsidian-knowledge --vault ~/Vault search "knowledge retrieval"
obsidian-knowledge --vault ~/Vault show "Permanent/Example.md"
obsidian-knowledge --vault ~/Vault related "Permanent/Example.md"
obsidian-knowledge --vault ~/Vault stats
```

`OBSIDIAN_VAULT` can supply the vault path. `--index` overrides the generated index path. Public defaults live in `config.edn`; copy `config.local.example.edn` to the gitignored `config.local.edn` for a private `:vault`, `:index-root`, `:index` or `:default-limit`. Runtime paths expand `${HERMES_HOME}`.

Search does not reindex automatically, so run `index` after changes when fresh results matter.

See `README.md` for installation and `command.md` for development commands.
