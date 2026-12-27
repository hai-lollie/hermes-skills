# Development commands

Run from this skill directory.

```bash
clojure -M:test
clj-kondo --lint src test
clojure -M:test:nrepl --bind 127.0.0.1 --port 7891
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  clojure -M:mutate src/obsidian/logic/pointers.clj --mutate-all --test-command "bash $H" --test-roots test/unit --no-coverage --max-workers 2
  clojure -M:mutate src/obsidian/plugin/config.clj --mutate-all --test-command "bash $H" --test-roots test/unit --no-coverage --max-workers 2
  clojure -M:mutate src/obsidian/plugin/cli.clj --mutate-all --test-command "bash $H" --test-roots test/unit --no-coverage --max-workers 2
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes.

Run the command against a temporary synthetic configuration, never a personal vault:

```bash
smoke_root="$(mktemp -d "${TMPDIR:-/tmp}/obsidian-smoke.XXXXXX")"
trap 'rm -rf "$smoke_root"' EXIT
cat > "$smoke_root/config.edn" <<EOF
{:vault "$smoke_root/vault"
 :shared-memory-root "$smoke_root/shared"
 :private-directories ["Private"]
 :maps {:home "Maps/Home.md"}
 :agent-access-note "System/Agent_Access.md"
 :private-entry-note "Private/START_HERE.md"}
EOF
export OBSIDIAN_CONFIG="$smoke_root/config.edn"
export OBSIDIAN_CONFIG_LOCAL="$smoke_root/missing-local.edn"
scripts/obsidian validate-config
scripts/obsidian resolve "Maps/Home.md"
scripts/obsidian pointer "Synthetic topic" "2026-12-21" "Maps/Home.md"
unset OBSIDIAN_CONFIG OBSIDIAN_CONFIG_LOCAL
rm -rf "$smoke_root"
trap - EXIT
```

Unit and integration tests use temporary synthetic paths and fake data only. Do not point test configuration at a real personal vault or shared-memory directory.
