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

The indexer reads only `.md` files, skips dot directories such as `.obsidian`, and writes the index outside the vault by default. Do not index a vault containing secrets unless its storage and access controls are appropriate.

## Commands

```bash
obsidian-knowledge --vault ~/Vault index
obsidian-knowledge --vault ~/Vault search "knowledge retrieval"
obsidian-knowledge --vault ~/Vault show "Permanent/Example.md"
obsidian-knowledge --vault ~/Vault related "Permanent/Example.md"
obsidian-knowledge --vault ~/Vault stats
```

`OBSIDIAN_VAULT` can supply the vault path. `--index` overrides the generated index path. Search does not reindex automatically, so run `index` after changes when fresh results matter.

See `README.md` for installation and `command.md` for development commands.
