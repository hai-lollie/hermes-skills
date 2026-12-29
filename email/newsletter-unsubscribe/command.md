# Newsletter Unsubscribe command reference

Exact shell invocations for operators. This file is documentation, not an auto-registered command.

## Prerequisites

Run from the skill directory. `main!` loads `config.edn` and both locale maps before executing the command.

```bash
clojure -X:run :command :schedules
```

The default `:command` is `:scan`. `:schedules` needs `:schedule :timezone` in `config.local.edn`.

## Fetch mail

```bash
clojure -X:run :command :fetch
```

Reads every provider in `:mail :providers` through email-reader, read-only, and replaces the normalized JSON in `messages-dir`. It prints `:messages-written`, `:errors`, `:coverage` and `:awaiting-staging`, never mail content. A fetch that got no mail and reports errors keeps the mail that still waits for a scan. Any other fetch replaces it, also when it found nothing or when only some providers failed.

An `:mcp` provider listed in `:awaiting-staging` is read from a private file the agent staged (see email-reader's `references/mcp-staging.md`). Its messages are **added** after the files already in `messages-dir`:

```bash
clojure -X:run :command :fetch :provider :assistant-mail :staged-file '"/path/to/assistant-mail.staged.json"'
```

The staged file is deleted after the run, whatever the outcome. Use another configuration with `:config '"/path/to/config.edn"'`; its sibling `config.local.edn` merges in.

## Scan normalized mail

```bash
clojure -X:run :command :scan
```

The scan reads `messages-dir`, updates `state-file` under an inter-process lock using unique same-directory tempfiles, prints only counts (`:messages-read`, `:campaigns`, `:pending`, `:waiting`), then removes temporary JSON messages. While a report is unacknowledged, messages it does not list are saved for the next report: `:waiting` counts their senders. State writes are fsynced and must support atomic replacement; the skill fails instead of downgrading to a non-atomic move.

## Inspect, deliver and acknowledge the report

```bash
clojure -X:run :command :pending
clojure -X:run :command :deliver
```

`:pending` prints the durable outbox as EDN. `:deliver` prints the regular-chat approval report without clearing it. With no pending report it prints nothing; the cron response is then `[SILENT]`.

After all approved actions have succeeded, been recorded with `:resolve` and had their results reported in the chat, acknowledge the exact report ID printed at the top of the report:

```bash
clojure -X:run :command :ack :report-id '"2026-12-14T12:00:00Z"'
```

A user reply in the attached report chat confirms that the report reached them. Do not acknowledge merely because printing succeeded. A stale or missing report ID fails without clearing a newer report. Unacknowledged reports and their campaign snapshots remain unchanged across rescans. Campaigns that wait behind one enter the report of the first scan after its `:ack`.

If an action fails or a Trash batch is partial, keep the report pending while verification or retries continue. When the user chooses retry later, keep the report and its action snapshot pending so the same campaign IDs remain resolvable. Only when the user explicitly confirms abandoning the selection, state that no unverified action will be recorded and use the guarded `:ack` command to release that exact report. Never acknowledge a retry-later selection.

## Record a verified action

After the approved action has succeeded and been verified:

```bash
clojure -X:run :command :resolve \
  :campaign-id '"campaign-0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"' \
  :action :unsubscribe
```

Use the opaque campaign ID printed beside the selected sender. Use `:action :trash` after a verified Trash batch. A verified unsubscribe suppresses future reports for that sender. A Trash action does not suppress future mail.

For the Proton reply fallback, add `:verification-method :verified-reply` only after a sender or provider confirmation verifies removal:

```bash
clojure -X:run :command :resolve \
  :campaign-id '"campaign-0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"' \
  :action :unsubscribe :verification-method :verified-reply
```

Sending the reply alone is not confirmation and must not be recorded as a resolution.

## Development commands

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  for source in $(find src -name '*.clj'); do
    clojure -M:mutate "$source" --test-command "bash $H" \
      --test-roots test/unit,test/integration --no-coverage --max-workers 4 || break
  done
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files and an absolute path to `email-reader` before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes.
