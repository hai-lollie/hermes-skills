# Proton Pass command reference

Exact shell invocations for operators. Run from the skill directory. Outputs never contain secret values.

## Session

```bash
clojure -X:run :command :status
```

## Fill one sign-in step

```bash
clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :identifier \
  :selector '"#username"' :page-origin '"https://account.proton.me"' :purpose '"<why the sign-in is needed>"'
clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :password \
  :selector '"#password"' :page-origin '"https://account.proton.me"' :purpose '"<why the sign-in is needed>"'
clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :one-time-code \
  :selector '"<live two-factor input selector>"' :page-origin '"https://account.proton.me"' \
  :purpose '"<why the sign-in is needed>"'
```

## Fill a card security code

```bash
clojure -X:run :command :fill-card-code :vault '"<vault>"' :item '"<card item>"' :card-ending '"<last four digits>"' \
  :page-origin '"https://shop.example"' :field-origin '"https://fields.example"' \
  :selector '"#securityCode"' :purpose '"<why the payment is made>"'
```

`:page-origin` takes one checkout origin or a vector of them: `:page-origin '["https://shop.example" "https://www.shop.example"]'`. Quote `:card-ending` as a string; an unquoted `1111` arrives as a number and is refused with `:invalid-card-ending`. `:field-origin` and every `:page-origin` value must be absolute URLs such as `"https://fields.example"`; anything else is refused with `:invalid-origin` before the browser or the vault is reached. The command prints only `{:filled :card-code, :card-ending "<last four digits>"}`.

## Fill on a remote browser

Add `:remote-browser` with the path of a private file holding the browser's `wss://` DevTools address to `fill` or `fill-card-code`. The host must be listed under `:remote-browser` `:hosts` in `config.local.edn`.

```bash
dir="${HERMES_HOME:-$HOME/.hermes}/local/proton-pass"
mkdir -p "$dir" && chmod 700 "$dir"
rm -f "$dir/remote-browser"
(umask 077 && set -o noclobber && <command that prints the wss:// address> > "$dir/remote-browser")
clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :password \
  :selector '"#password"' :page-origin '"https://account.example"' :purpose '"<why the sign-in is needed>"' \
  :remote-browser "\"$dir/remote-browser\""
clojure -X:run :command :fill-card-code :vault '"<vault>"' :item '"<card item>"' :card-ending '"<last four digits>"' \
  :page-origin '"https://shop.example"' :field-origin '"https://fields.example"' \
  :selector '"#securityCode"' :purpose '"<why the payment is made>"' \
  :remote-browser "\"$dir/remote-browser\""
rm -f "$dir/remote-browser"
```

Never pass the address itself as an argument. The path is an EDN string, so it needs the inner quotes. Leave `:remote-browser` out to go back to the configured browser selection: a `:devtools-endpoint` in `config.local.edn` if one is set (remove it to use the managed local browser), otherwise the managed local browser. A command that carries `:remote-browser` with an empty, `nil` or non-path value is refused, never sent to another browser.

Personal overrides go in `config.local.edn` beside `config.edn`; it is git-ignored and deep-merged automatically. To use another directory, point `:config` at that directory's complete base `config.edn` (its sibling `config.local.edn` is merged too), never at the local file itself: `:config '"/path/to/config.edn"'`.

## Discover items without secrets

`discover` runs inside the skill's own resolved session (including a `:session-dir` override) and prints only names and types, never IDs or secret fields:

```bash
clojure -X:run :command :discover
clojure -X:run :command :discover :vault '"<vault>"'
```

## Development

```bash
clojure -M:test
clojure -M:test unit
clojure -M:test integration
clojure -M:test browser
clj-kondo --lint src test
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  clojure -M:mutate src/proton_pass/logic/access.clj --mutate-all \
    --test-command "bash $H unit integration" --test-roots test --no-coverage --max-workers 2
  clojure -M:mutate src/proton_pass/plugin/card_fill.clj --mutate-all \
    --test-command "bash $H unit integration" --test-roots test --no-coverage --max-workers 2
  clojure -M:mutate src/proton_pass/plugin/devtools.clj --mutate-all \
    --test-command "bash $H browser" --test-roots test --no-coverage --max-workers 2
  clojure -M:mutate src/proton_pass/logic/remote_browser.clj --mutate-all \
    --test-command "bash $H unit integration" --test-roots test --no-coverage --max-workers 2
  clojure -M:mutate src/proton_pass/plugin/remote_browser.clj --mutate-all \
    --test-command "bash $H unit integration" --test-roots test --no-coverage --max-workers 2
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files before running `clojure -M:test` with the suites named after it. Run `bash "$H" --check` first and trust a score only when it passes. The pinned `clj-mutate` defaults to `:spec` and `:cov` aliases this project does not define, so always pass the test command and `--no-coverage`. Keep `--max-workers 2`: more parallel workers slow every run until mutants report timeouts.
