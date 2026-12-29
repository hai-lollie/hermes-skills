# NFe Archiver command reference

Run commands from the skill directory. The CLI is intended for private operator logs. Raw errors can contain message identifiers or provider diagnostics, so do not paste them into chat or public cron reports. The pending plan is private and is written to `plan-file`.

## Collect and prepare uploads

```bash
clojure -X:run :command :archive
```

Use an explicit configuration:

```bash
clojure -X:run :command :archive :config '"/absolute/path/to/config.edn"'
```

`:mail :providers` must name at least one mailbox in `config.local.edn`. Without one, `:archive` is refused with `:no-mail-providers` before anything is saved, and so is every command while `:mail :mark-read?` is on.

This command only reads the mailbox, unless `:mail :mark-read?` is on: then every command finishes by marking fully archived mail as read. It writes downloaded PDFs beneath `runtime-dir`, updates `state-file` through `tempfile`, and writes `plan-file`.

## Deliver pending documents

`deliver` uploads every pending entry. Proton Drive uses the Drive CLI (`proton-drive`), then downloads the stored copy and archives the entry only when its SHA-256 matches. Sign in once with `PROTON_DRIVE_CREDENTIALS_STORE=pass proton-drive auth login`. When the CLI is missing or signed out, entries stay pending, counted under `:browser-required` and `:drive-cli-unavailable`, for [the browser procedure](references/browser-upload.md). `:ignored` and `:needs-review` outcomes also remain pending with their local PDFs. A checksum-matched ignore is treated as already uploaded and can archive after verification. A `:cleanup-failed` count means a local PDF, a verification copy or a Drive transfer copy is still under `runtime-dir`: a PDF that changed after its upload is kept on purpose. Verification copies sit in `proton-drive/verify*` and transfer copies in `proton-drive/staging`; delete transfer copies only as the [Drive Handler](../../file-management/proton-drive-handler/SKILL.md) describes. Injected destinations call their own `upload!` and `verify!` effects.

```bash
clojure -X:run :command :deliver \
  :verified-at '"2026-12-14T18:00:00-03:00"'
```

Replace `verified-at` with the current ISO-8601 timestamp, including an explicit offset. Delivery validates it before any upload, then captures and stores a fresh timestamp after each successful verification. The manual `ack` command preserves the operator-supplied verification timestamp.

## Acknowledge one verified upload

Replace the synthetic fiscal ID, SHA-256 fingerprint, destination path, timestamp and byte count with values from the verified plan entry. Copy `remote-path` exactly from that entry:

```bash
clojure -X:run :command :ack \
  :fiscal-id '"00000000000000000000000000000000000000000000"' \
  :sha256 '"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"' \
  :remote-path '"2026/shopping/00000000000-NFe-Dez-07-example-000123-nfe.pdf"' \
  :destination-confirmed true \
  :verified-at '"2026-12-14T18:00:00-03:00"' \
  :size 12345
```

Acknowledgement requires a pending fiscal ID, its exact SHA-256 fingerprint and destination path, a valid ISO-8601 offset verification timestamp and destination-handler verification. The fingerprint and destination must still match pending state, and the fingerprint must match the local PDF. For Proton Drive, `:destination-confirmed true` is the operator's attestation that the remote checksum was actually checked by following [the browser upload procedure](references/browser-upload.md); it is not a substitute for that check. The command moves the document to archived state and deletes its local PDF. Do not use it to bypass destination verification.

## Record a payment reminder

Only with `:mail :mark-read?` on. After creating the reminder for one bill listed under `:reminders` in the plan:

```bash
clojure -X:run :command :reminded :fiscal-id '"bill-00000000000000000000000000000000"'
```

## Development commands

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  for source in src/nfe_archiver/logic/*.clj src/nfe_archiver/plugin/*.clj; do
    clojure -M:mutate "$source" --test-command "bash $H" \
      --test-roots test/unit,test/integration --no-coverage --max-workers 4 || break
  done
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files and absolute paths to `email-reader` and `proton-drive-handler` before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes. Inspect every mutation survivor rather than weakening a test to hide it.

Before any suite or mutation run, put blocking stand-ins for `proton-drive` and `himalaya` first on `PATH` (scripts that log their arguments and exit 127), and check their log stays empty after the unchanged suite. The unchanged suite never calls either CLI, but some destination mutants drop the injected effects and reach the real `proton-drive`: with a signed-in CLI they would read from, and could upload synthetic PDFs to, the real Drive. The stand-in fails those mutants instead.
