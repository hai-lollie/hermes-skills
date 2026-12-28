---
name: proton-drive-handler
description: Use when navigating, reading, uploading or downloading Proton Drive files.
---

# Proton Drive Handler

Reusable Proton Drive file operations for Hermes skills. Pure path, duplicate-policy and Drive CLI output rules live in `logic/`; the Proton Drive CLI, process, browser-effect and command adapters live in `plugin/`.

## Providers and fallbacks

Two injectable dependencies, both default:

1. **Proton Drive CLI** (`proton-drive`) performs every remote effect. Its session lives in the password store (`PROTON_DRIVE_CREDENTIALS_STORE=pass`).
2. **Proton Pass** (the `proton-pass` skill) signs in to Proton Drive's web app when the browser fallback is needed. Browser plans carry `:sign-in {:provider :proton-pass ...}`.

Order: injected `effects` map, then the Drive CLI, then an explicit `browser-required` plan. When the CLI is missing or signed out, the plan says so with `:fallback {:from :drive-cli :reason :drive-cli-unavailable}`. Never treat a fallback as success.

## Configuration

`config.edn` holds generic defaults; personal values go in the git-ignored `config.local.edn` (start from `config.local.example.edn`), which is deep-merged over it:

```clojure
;; config.edn
{:override false
 :runtime-dir "${HERMES_HOME}/proton-drive"
 :effects-provider :drive-cli
 :drive-cli {:command "proton-drive" :credentials-store "pass" :remote-prefix "/my-files" :timeout-ms 600000}
 :sign-in {:provider :proton-pass}}

;; config.local.edn
{:root "<Drive folder>" :sign-in {:vault "<Proton Pass vault>" :item "<Proton login item>"}}
```

- `root` is required; a missing root is refused as `:missing-root`, never guessed.
- `root` must be a safe relative Drive folder. Absolute paths, parent traversal, backslashes and empty segments are rejected.
- `override false` ignores an existing remote file without invoking storage; the CLI upload also uses `skip` as a second guard.
- `override true` compares local and remote SHA-256 checksums. The Drive CLI downloads the remote copy to a private workspace to fingerprint it. Identical content is ignored; different content is replaced (`replace`, the old file goes to Drive's trash). A missing checksum returns `needs-review` and never overwrites blindly.
- `:effects-provider :browser` skips the Drive CLI entirely.
- The fingerprinted snapshot and the transfer workspaces live in `<runtime-dir>/staging` (owner-only) and are removed after each transfer, with one exception: after `:cleanup-failed`, the `transfer*` workspace is kept, because a Drive CLI process may still be writing to it. It can hold a plaintext copy of the file. Confirm that the whole process group has exited: `pgrep -g <process-group>` (the `:process-group` from the refusal) must exit with status 1, meaning no process matched. Any other status, even with empty output, is an error and confirms nothing. Only then delete every directory listed in the refusal's `:workspaces` (a checksum download keeps two nested ones). If the group ID is unknown, keep the workspaces.
- A transfer workspace that cannot be removed is refused as `:workspace-not-removed`, even after a successful transfer: it can hold a plaintext copy. When an earlier failure is what gets refused, that refusal keeps its own `:reason` and still lists the directory. Delete every directory in a refusal's `:workspaces`, then run the operation again.
- An upload whose private snapshot folder can't be deleted still counts; its outcome names the folder under `:leftover`. A failed upload names it in its refusal's data. With `:cleanup-retry` set, one retry and a notice are scheduled as one-time Hermes cron jobs. When `:scheduled` is `false`, or `:cleanup-retry` is not set, tell the user which folder is left and offer the `:clean-up` command. Never delete a leftover folder with `rm`: `:clean-up` refuses anything that does not look like such a snapshot, and after a refusal the user decides.
- Local paths reach the Drive CLI with glob characters escaped (`[`, `*`, `?`, `{` become one-character classes), because CLI 0.9.0 expands them as globs.
- Linux only: every Drive CLI call runs under `setsid`, and the runner stops and confirms the whole process group with `pgrep` after each call.

## Handler contract

`proton-drive.plugin.handler/DriveHandler` provides `list-files!`, `ensure-folder!`, `file-metadata!`, `upload-file!`, `download-file!` and `read-pdf-text!`. Effects are `list-files!`, `ensure-folders!`, `remote-metadata!`, `store!` and `download!`. `proton-drive.plugin.drive-cli/drive-cli-effects!` builds them over the Drive CLI from settings and an injected command runner. With no effects, operations return a `browser-required` plan rather than pretending that a remote action happened.

## Upload procedure

1. On the Drive CLI path, copy the local file into an owner-only snapshot under `<runtime-dir>/staging` and compute that snapshot's SHA-256 fingerprint, so later edits to the source cannot reach Drive under the earlier checksum. The browser path has no snapshot: its `browser-required` plan returns the original `:local-path` and a SHA-256 of the original file, and the browser attaches that path later. Do not edit the file until the browser upload is verified; the browser check covers only name and size, so a same-size edit would pass it.
2. Read remote existence, size and, under `override true` for files, the remote SHA-256.
3. Call `upload-decision`.
4. For `store`, ensure parent folders (a file in a folder's place is refused as `:folder-conflict`), stage the snapshot under its planned name and upload it.
5. Verify the exact remote name and plaintext size (`activeRevision.claimedSize`). A transfer summary alone is never success; a skipped or mismatched upload is refused as `:upload-unverified`.
6. For `browser-required`, sign in with Proton Pass and follow [references/browser-effects.md](references/browser-effects.md).

## Commands

Read [command.md](command.md) for exact invocations. Command output is operator data and may contain remote paths, so do not print it in routine cron reports. Setup and the full fallback table are in [README.md](README.md).

## Verification

Use test-first changes. Unit tests cover paths, duplicate policy and Drive CLI output shapes. Integration tests use real temporary files, a fake in-memory Drive CLI, real process runners and injected browser effects. Run unit, integration, static and mutation checks before any live Proton rehearsal, and rehearse only in a throwaway Drive folder that you delete afterwards.
