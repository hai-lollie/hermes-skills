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

Use a private configuration with `:config '"/path/to/config.local.edn"'`.

## Development

```bash
clojure -M:test
clojure -M:test unit
clojure -M:test integration
clojure -M:test browser
clj-kondo --lint src test
clojure -M:mutate src/proton_pass/logic/access.clj --mutate-all
```
