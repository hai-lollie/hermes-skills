# Configuration

## Files

`config.edn` contains generic public defaults. `config.template.edn` documents every environment-specific variable. Copy the template to `config.local.edn` for local values.

Local settings recursively override public settings. A local scalar can replace a public map, and a local map merges with the public map.

## Variables

| Key | Required shape | Meaning |
|---|---|---|
| `:vault` | Absolute path string | Root used to resolve vault-relative notes. |
| `:shared-memory-root` | Absolute path string | Location of the agent-facing context or index files. |
| `:private-directories` | Vector of relative directory strings | Private subtrees that may be excluded from indexes. |
| `:maps` | Map of keyword labels to relative `.md` paths | Topic-map discovery notes. |
| `:agent-access-note` | Relative `.md` path | Instructions for agents entering through shared memory. |
| `:private-entry-note` | Relative `.md` path | Link-only private discovery entrance. |

Relative note paths cannot be absolute, contain backslashes, contain empty or `.` or `..` segments, or end in anything other than `.md`.

`${HERMES_HOME}` expands in `:vault` and `:shared-memory-root`. If it is unset or blank, `HOME` supplies the path to `~/.hermes`.

## Configuration-file selection

The command reads `config.edn` and `config.local.edn` from the skill directory. Two optional environment variables select different files, which is useful for testing or multiple installations:

- `OBSIDIAN_CONFIG`: public or primary EDN file.
- `OBSIDIAN_CONFIG_LOCAL`: local override EDN file. It may be absent.

Environment values used for `${HERMES_HOME}` expansion come from the process environment.

## Validation

`obsidian validate-config` reads and validates the merged settings. Its output contains only counts, not configured paths:

```text
{:valid true, :private-directories 1, :maps 5}
```

Invalid roots, collections or note paths fail with an `ExceptionInfo` explanation.
