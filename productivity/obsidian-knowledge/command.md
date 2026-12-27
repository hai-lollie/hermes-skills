# Development commands

Run from this skill directory.

```bash
clojure -M:test
clj-kondo --lint src test
clojure -M:test:nrepl --bind 127.0.0.1 --port 7888
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  clojure -M:mutate src/obsidian_knowledge/logic/notes.clj --mutate-all --test-command "bash $H" --test-roots test/unit --no-coverage --max-workers 2
  clojure -M:mutate src/obsidian_knowledge/plugin/index.clj --mutate-all --test-command "bash $H" --test-roots test/unit --no-coverage --max-workers 2
  clojure -M:mutate src/obsidian_knowledge/plugin/cli.clj --mutate-all --test-command "bash $H" --test-roots test/unit --no-coverage --max-workers 2
  clojure -M:mutate src/obsidian_knowledge/plugin/config.clj --mutate-all --test-command "bash $H" --test-roots test/unit --no-coverage --max-workers 2
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes.

The smoke test uses only synthetic notes and an explicit temporary index for every indexed command. It never reads or overwrites the configured index. Run it from this skill directory:

```bash
smoke_root="$(mktemp -d "${TMPDIR:-/tmp}/obsidian-knowledge-smoke.XXXXXX")"
trap 'rm -rf "$smoke_root"' EXIT
mkdir -p "$smoke_root/vault/Permanent"
printf '%s\n' '# Memory A' '' 'Synthetic memory. [[B]]' > "$smoke_root/vault/Permanent/A.md"
printf '%s\n' '# Memory B' '' 'Synthetic related note.' > "$smoke_root/vault/Permanent/B.md"
scripts/obsidian-knowledge --vault "$smoke_root/vault" --index "$smoke_root/index.edn" index
scripts/obsidian-knowledge --vault "$smoke_root/vault" --index "$smoke_root/index.edn" search "memory"
scripts/obsidian-knowledge --vault "$smoke_root/vault" --index "$smoke_root/index.edn" show "Permanent/A.md"
scripts/obsidian-knowledge --vault "$smoke_root/vault" --index "$smoke_root/index.edn" related "Permanent/A.md"
scripts/obsidian-knowledge --vault "$smoke_root/vault" --index "$smoke_root/index.edn" stats
rm -rf "$smoke_root"
trap - EXIT
```

The cleanup covers both the temporary vault and index, including on failure. Never use a real personal vault as a test fixture.
