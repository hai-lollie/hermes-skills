---
name: proton-drive-handler
description: Use when navigating, reading, uploading or downloading Proton Drive files.
---

# Proton Drive Handler

Reusable Proton Drive file operations for Hermes skills. Pure path and duplicate-policy logic lives in `logic/`; injected browser effects, local files and the CLI live in `plugin/`.

## Configuration

`config.edn` contains:

```clojure
{:root "77_NFe"
 :override false
 :runtime-dir "${HERMES_HOME}/proton-drive"}
```

- `root` can be any safe relative Drive folder. Absolute paths, parent traversal, backslashes and empty segments are rejected.
- `override false` ignores an existing remote file without invoking storage or accepting an overwrite prompt.
- `override true` compares local and remote SHA-256 checksums. Identical content is ignored; different content can be stored. A missing checksum returns `needs-review` and never overwrites blindly.
- New files and different content return `store`.

## Handler contract

`proton-drive.plugin.handler/DriveHandler` provides:

- `list-files!`
- `ensure-folder!`
- `file-metadata!`
- `upload-file!`
- `download-file!`
- `read-pdf-text!`

Build a handler with `handler` and inject browser effects as a map. Supported effects are `list-files!`, `ensure-folders!`, `remote-metadata!`, `store!` and `download!`. With no effects, operations return an explicit `browser-required` plan rather than pretending that a remote action happened.

Library callers can pass `settings` and `effects` directly to `plugin.cli/main!`. Other Proton-product skills should reuse the authentication and browser-effect procedures rather than duplicating Drive navigation.

## Duplicate upload procedure

1. Compute the local SHA-256 fingerprint.
2. Read remote existence and checksum metadata.
3. Call `upload-decision` with `override`, `remote-exists?`, `local-sha256` and `remote-sha256`.
4. For `store`, ensure parent folders and invoke storage. For `browser-required`, follow [references/browser-effects.md](references/browser-effects.md).
5. Verify the exact remote filename and size. Do not acknowledge an upload from a transfer count alone.
6. For `override true`, download the remote file before comparison when the web app exposes no checksum. Identical files are ignored; different files may be overwritten. Never overwrite without a remote checksum.

## Commands

Read [command.md](command.md) for exact CLI invocations and development commands. CLI output is operator data and may contain remote paths, so do not print it in routine cron reports.

## Verification

Use test-first changes. Unit tests cover path and duplicate policy. Integration tests use real temporary files, generated PDFs and injected browser effects. Run unit, integration, static and mutation checks before any live Proton rehearsal.
