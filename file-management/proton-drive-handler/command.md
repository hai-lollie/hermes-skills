# Proton Drive Handler command reference

Run commands from the skill directory. `local-path` is a local file for plan and upload, and the destination for download. `remote-path` is relative to the configured root.

## Create an upload plan

```bash
clojure -X:run :command :plan \
  :local-path '"/absolute/path/invoice.pdf"' \
  :remote-path '"2026/health/invoice.pdf"'
```

With no injected effects, this returns `browser-required`, the full remote path, local SHA-256 and configured override policy.

## List a folder

```bash
clojure -X:run :command :list :remote-path '"2026/health"'
```

## Download and fingerprint a file

```bash
clojure -X:run :command :download \
  :remote-path '"2026/health/invoice.pdf"' \
  :local-path '"/absolute/path/downloaded.pdf"'
```

The CLI also accepts `:command :upload`. Remote effects are injected by library callers through `plugin.cli/main!`; EDN configuration contains no executable browser code.

## Development commands

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
for source in src/proton_drive/logic/*.clj src/proton_drive/plugin/*.clj; do
  clojure -M:mutate "$source" --test-command "clojure -M:test" \
    --test-roots test/unit,test/integration --no-coverage --max-workers 4 --mutate-all || exit 1
done
```
