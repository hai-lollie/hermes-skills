# Proton Drive Handler

A reusable Hermes skill for Proton Drive navigation, metadata, uploads, downloads and PDF text reading. It provides a Clojure `DriveHandler` contract with injected browser effects, safe remote paths, SHA-256 verification and configurable duplicate handling.

## Configuration

The default root is `77_NFe`. Set `override false` to ignore existing files. Set `override true` to compare local and remote SHA-256 checksums: identical content is ignored, different content may be stored, and an unavailable remote checksum requires review instead of overwriting.

`config.local.edn` can override `root`, `override` and runtime paths. It is ignored by git.

## Use

Run upload plans, listings and downloads with `clojure -X:run` as documented in `command.md`. Library users build a handler with `proton-drive.plugin.handler/handler` and inject browser effects. Configuration alone returns an explicit `browser-required` result.

See `references/browser-effects.md` for authenticated browser operations and duplicate-alert handling.

## Architecture

Pure path and duplicate-policy code lives under `logic/`. Injected browser effects, local files, checksums and the CLI live under `plugin/`. Side-effecting functions and their callers use `!` names.

Tests use synthetic files and injected effects, with unit tests in `test/unit` and real-file integration tests in `test/integration`.
