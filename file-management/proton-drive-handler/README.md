# Proton Drive Handler for Hermes Agent

A Hermes skill that lists, uploads, downloads and verifies files in Proton Drive for other skills, with SHA-256 duplicate handling. The official Proton Drive CLI does the remote work by default; Proton Pass signs in to the web app when the browser fallback is needed.

## What it does

- Validates Drive paths under a configured root folder
- Lists folders, creates missing folders, uploads, downloads and reads PDF text
- Applies a duplicate policy before any write: skip existing files, or compare SHA-256 and replace only different content
- Uploads an owner-only snapshot of the file it fingerprinted, then verifies the exact remote name and plaintext size before reporting success
- Falls back to an explicit browser plan, never a silent success, when the Drive CLI is unavailable

## Requirements

- Hermes Agent and the Clojure CLI
- [Proton Drive CLI](https://proton.me/support/drive-cli) 0.9 or later on `PATH` as `proton-drive`
- [`pass`](https://www.passwordstore.org/) for the Drive CLI session on a headless host
- Linux with `setsid` (util-linux) and `pgrep` (procps): every Drive CLI call runs in its own session so the whole process group can be stopped and confirmed gone. macOS and Windows are not supported.
- For the browser fallback: the [`proton-pass`](../../security/proton-pass/README.md) skill and Hermes's managed browser

## Install

Install the process tools first (most distributions ship them already):

```bash
# Fedora, RHEL
sudo dnf install util-linux-core procps-ng
# Debian, Ubuntu
sudo apt install util-linux procps
# Check
command -v setsid pgrep
```

```bash
cd ~/.hermes/skills/file-management/proton-drive-handler
PROTON_DRIVE_CREDENTIALS_STORE=pass proton-drive auth login
PROTON_DRIVE_CREDENTIALS_STORE=pass proton-drive filesystem list /my-files
clojure -M:test
```

`auth login` prints a URL you can open on any device. Without `PROTON_DRIVE_CREDENTIALS_STORE=pass` the CLI saves its session to the desktop keyring, which is locked on a headless server, so the login is lost.

## Configure

The published `config.edn` holds only generic defaults:

```clojure
{:override false
 :runtime-dir "${HERMES_HOME}/proton-drive"
 :effects-provider :drive-cli
 :drive-cli {:command "proton-drive"
             :credentials-store "pass"
             :remote-prefix "/my-files"
             :timeout-ms 600000}
 :sign-in {:provider :proton-pass}}
```

Your own values live in `config.local.edn`, which git ignores and the skill deep-merges over `config.edn`. Copy the example and fill it in:

```bash
cp config.local.example.edn config.local.edn
```

```clojure
{:root "<Drive folder>"
 :sign-in {:vault "<Proton Pass vault>"
           :item "<Proton login item>"}}
```

`:root` is required: without it every command refuses with `:missing-root` instead of guessing a folder. The fingerprinted snapshot and the transfer workspaces live in `<runtime-dir>/staging` with owner-only permissions and are removed after each transfer. The exception is `:cleanup-failed`: the `transfer*` workspace is then kept on purpose, because a Drive CLI process may still be writing to it, and it can hold a plaintext copy of the file. Confirm that the whole process group has exited: `pgrep -g <process-group>` (the `:process-group` from the refusal) must exit with status 1, meaning no process matched. Any other status, even with empty output, is an error and confirms nothing. Only then delete every directory listed in the refusal's `:workspaces` (a checksum download keeps two nested ones). If the group ID is unknown, keep the workspaces. Browser uploads use no snapshot: they attach the original file, so leave it unchanged until the upload is verified. Local paths are passed to the Drive CLI with glob characters escaped, so names such as `invoice[1].pdf` upload literally. Any other key can be overridden the same way, for example `{:drive-cli {:timeout-ms 60000}}`.

### When the private copy can't be deleted

An upload works on an owner-only snapshot, `<runtime-dir>/staging/snapshot*`. If that folder can't be deleted afterwards, the upload still counts, and its outcome names the folder under `:leftover`; a failed upload names it in its refusal's data, and a JVM error carries it as a suppressed exception. With `:cleanup-retry` set, two one-time Hermes cron jobs are created as well: a retry after `:after-minutes`, and a notice after one minute that says whether the retry was scheduled. Both deliver to `:deliver`, and both contain the folder's path, never the file's name. They are agent jobs, because the Hermes Inbox takes no script-only jobs.

| Key in `:cleanup-retry` | Default | Meaning |
| --- | --- | --- |
| `:deliver` | `"origin"` | where both messages go, any `hermes cron create --deliver` target |
| `:after-minutes` | `60` | when the retry runs |
| `:command` | `"hermes"` | the Hermes executable |

`:leftover` then also holds `:scheduled` and `:announced`, one per job, and `:retry-at` once the retry exists. After `:scheduled false`, run the clean-up command from [command.md](command.md) yourself. A folder path with line breaks or control characters is never put into a job. A scheduler that fails never changes the upload's own result. Set `:cleanup-retry` only on a host with Hermes; it is off by default.

## Usage

```bash
clojure -X:run :command :upload :local-path '"/path/invoice.pdf"' :remote-path '"2026/receipts/invoice.pdf"'
clojure -X:run :command :list :remote-path '"2026/receipts"'
clojure -X:run :command :download :remote-path '"2026/receipts/invoice.pdf"' :local-path '"/tmp/invoice.pdf"'
clojure -X:run :command :plan :local-path '"/path/invoice.pdf"' :remote-path '"2026/receipts/invoice.pdf"'
```

From Clojure, inject your own dependencies:

```clojure
(require '[proton-drive.plugin.cli :as cli])

(cli/main! {:command :upload :settings settings :local-path local-path :remote-path remote-path
            :run-command! my-runner})   ; replaces the proton-drive process runner
(cli/main! {:command :upload :settings settings :local-path local-path :remote-path remote-path
            :effects my-effects})       ; replaces every remote effect
```

## Duplicate policy

| Remote file | `override` | Content | Outcome |
| --- | --- | --- | --- |
| absent | any | any | `:store`, verified |
| present | `false` | any | `:ignore :override-disabled`, nothing uploaded |
| present | `true` | identical SHA-256 | `:ignore :checksum-match` |
| present | `true` | different | `:store` with `replace`; the old file goes to Drive's trash |
| present | `true` | remote checksum unavailable | `:needs-review` |

## Fallbacks

| Situation | Outcome | What to do |
| --- | --- | --- |
| Drive CLI signed in | remote work through the CLI | nothing |
| Drive CLI missing or signed out | `:browser-required` with `:fallback {:from :drive-cli :reason :drive-cli-unavailable}` | log in again (above), or follow the browser plan |
| `:effects-provider :browser` | `:browser-required` with `:sign-in` | follow [references/browser-effects.md](references/browser-effects.md) |
| Browser sign-in, Proton Pass ready | `proton-pass` `fill` for identifier, password and one-time code | nothing |
| Browser sign-in, Proton Pass unavailable | Hermes `browser_vault` item for `https://account.proton.me` | say that the vault fallback was used |
| Upload skipped or size mismatch | `:upload-unverified` refusal | inspect the remote file; never acknowledge |
| A file sits where a folder belongs | `:folder-conflict` refusal | rename or move the remote file; nothing is created over it |
| An upload's private copy not deleted | the normal outcome plus `:leftover` | nothing with `:cleanup-retry` set and `:scheduled true`; otherwise run `:clean-up` |
| `:cleanup-retry` is not a map | `:invalid-cleanup-retry` refusal before anything is uploaded | fix the setting, or leave it out |
| `:clean-up` on a folder not named like an upload's snapshot, a link, a folder others can read, or one with more than one file | `:not-a-snapshot` refusal, nothing deleted | check the path |
| `:clean-up` can't delete the copy | `:leftover-not-removed` refusal | check the folder's permissions, then delete it by hand |
| CLI command past its deadline | `:command-timed-out` refusal | retry later or raise `:timeout-ms` |
| A command's processes not confirmed stopped | `:cleanup-failed` refusal; the `transfer*` workspaces in `<runtime-dir>/staging` are kept | run `pgrep -g <process-group>` from the refusal; only when it exits with status 1, delete every path in `:workspaces` and retry |
| Downloading a folder path | `:download-failed` refusal; the local file is untouched | download individual files |

## Develop

```bash
clojure -M:test
clj-kondo --lint src test
```

Pure rules live under `logic/`; side effects live under `plugin/` and end in `!`. The fake Drive CLI in `test/integration/proton_drive/fake_drive.clj` answers with output shapes captured from the real CLI (`test/fixtures/drive-cli`, synthetic values). Live rehearsals use a throwaway Drive folder that is deleted afterwards.
