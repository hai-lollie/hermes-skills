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

Personal overrides go in `config.local.edn` beside `config.edn`; it is git-ignored and deep-merged automatically. To use another directory, point `:config` at that directory's complete base `config.edn` (its sibling `config.local.edn` is merged too), never at the local file itself: `:config '"/path/to/config.edn"'`.

## Discover items without secrets

Bare `pass-cli` commands use the CLI's default session, not this skill's. Point them at the skill's session directory (the resolved `:session-dir`, including any local override):

```bash
export PROTON_PASS_SESSION_DIR="${HERMES_HOME:-$HOME/.hermes}/pass-cli-session"
clojure -X:run :command :status
pass-cli vault list --output json
pass-cli share list --output json
pass-cli item list --vault-name "<vault>" --output json
```

## Development

```bash
clojure -M:test
clojure -M:test unit
clojure -M:test integration
clojure -M:test browser
clj-kondo --lint src test
clojure -M:mutate src/proton_pass/logic/access.clj --mutate-all \
  --test-command "clojure -M:test unit integration" --test-roots test --no-coverage --max-workers 2
clojure -M:mutate src/proton_pass/plugin/devtools.clj --mutate-all \
  --test-command "clojure -M:test browser" --test-roots test --no-coverage --max-workers 2
```

The pinned `clj-mutate` defaults to `:spec` and `:cov` aliases this project does not define, so always pass the test command and `--no-coverage`. Keep `--max-workers 2`: more parallel workers slow every run until mutants report timeouts.
