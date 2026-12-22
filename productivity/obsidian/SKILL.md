---
name: obsidian
description: Use when reading, searching, creating or editing Obsidian Markdown notes and shared-memory pointers.
version: 1.0.0
author: Teknium (teknium1), Hermes Agent; hai-lollie
license: MIT
platforms: [linux, macos]
metadata:
  hermes:
    tags: [Obsidian, Notes, Markdown, Vault, Shared Memory]
    related_skills: [obsidian-knowledge]
---

# Obsidian Vault

Use this skill for filesystem-first Obsidian work: reading notes, listing notes, searching Markdown, creating notes, editing notes and resolving shared-memory pointers.

## Resolve configuration

If `config.local.edn` is absent, copy `config.template.edn` to create it and replace the generic values. If it already exists, preserve it and read its existing settings. Never overwrite local configuration during setup.

Every environment-specific setting is documented in the template. Local values recursively override `config.edn`.

The vault and shared-memory roots must be absolute paths. Note pointers are always vault-relative Markdown paths. Private directories, topic maps and access notes are configurable, not hardcoded.

See `references/configuration.md` for every setting and the optional configuration-file environment variables.

## Read and resolve notes

Resolve configured values before calling file tools. File tools require concrete absolute paths and do not expand environment variables.

Use `read_file` for note contents and `search_files` for filename or content searches. Resolve a pointer against the configured vault before reading it. Check the note's source, confidence and verification metadata before treating a claim as current.

The helper command validates configuration and resolves pointers without indexing note content:

```bash
obsidian validate-config
obsidian resolve "Maps/Home.md"
obsidian pointer "Example topic" "2026-12-21" "Maps/Home.md"
```

## Shared-memory source of truth

Shared memory here means any compact, agent-facing Markdown context layer used across agents or sessions. Team runbooks, project context indexes and operational notes all fit the same pattern.

Obsidian Markdown is canonical for information stored in the vault. The shared context layer holds runtime rules and pointers, not parallel summaries.

For migrated information, keep only a topic label, original relevant date and exact vault-relative path in shared memory. Read and update details in the canonical Obsidian note. A pointer is an access route, not evidence that information is missing.

For bulk moves, follow `references/shared-memory-migration.md`.

## Private notes

Configured private directories may be excluded from derived indexes. An index miss does not prove that a note is absent. Follow an exact pointer or use filesystem-first searches without creating a private-content index.

Keep sensitive material within its documented privacy boundary. Do not copy it into public artifacts, general summaries or non-private notes.

## Create and edit

Use `write_file` for a new note and `patch` for focused changes. Read the target before editing. Preserve original evidence dates, attribution, contradictions and uncertainty. Update `updated` after a material revision, but do not refresh `last_verified` merely because content moved.

Obsidian links notes with `[[Note Name]]` or `[[path/to/note.md|Alias]]`. Link new notes from an appropriate map so agents can discover them.
