# Proton Drive Handler command reference

Exact shell invocations for operators. Run from the skill directory. Use EDN strings for paths.

## Upload, list and download

Set `:root` in `config.local.edn` first (see `config.local.example.edn`).

```bash
clojure -X:run :command :upload :local-path '"/path/to/invoice.pdf"' :remote-path '"2026/receipts/invoice.pdf"'
clojure -X:run :command :list :remote-path '"2026/receipts"'
clojure -X:run :command :download :remote-path '"2026/receipts/invoice.pdf"' :local-path '"/tmp/copy.pdf"'
```

`:plan` is a dry run: it computes the local fingerprint and the destination and never touches Drive.

```bash
clojure -X:run :command :plan :local-path '"/path/to/invoice.pdf"' :remote-path '"2026/receipts/invoice.pdf"'
```

Personal values go in `config.local.edn` beside `config.edn`; it is git-ignored and deep-merged automatically. To use another directory, point `:config` at that directory's complete base `config.edn` (its sibling `config.local.edn` is merged too), never at the local file itself: `:config '"/path/to/config.edn"'`.

## Clean up a copy left behind

When an upload's outcome has `:leftover`, pass its `:path`. Only an absolute path named like an upload's snapshot is accepted, for an owner-only folder that holds at most one file. The command checks the shape, not who made the folder, so pass only a path from `:leftover`, and keep `:runtime-dir` below a folder that only you can change.

```bash
clojure -X:run :command :clean-up :leftover-path '"/path/to/proton-drive/staging/snapshot123"'
```

## Drive CLI session

```bash
PROTON_DRIVE_CREDENTIALS_STORE=pass proton-drive auth login
PROTON_DRIVE_CREDENTIALS_STORE=pass proton-drive filesystem list /my-files
```

`auth login` prints a URL to finish in any browser. Without the variable the CLI tries the desktop keyring, which is locked on a headless server, and the session is lost.

## Development

```bash
clojure -M:test
clojure -M:test unit
clojure -M:test integration
clj-kondo --lint src test
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  clojure -M:mutate src/proton_drive/plugin/drive_cli.clj --mutate-all \
    --test-command "bash $H" --test-roots "test" --no-coverage --max-workers 2
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes. Keep `--max-workers 2`: more parallel workers slow every run until mutants report timeouts.
