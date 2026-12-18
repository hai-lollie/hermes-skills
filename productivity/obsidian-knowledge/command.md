# Development commands

Run from this skill directory.

```bash
clojure -M:test
clj-kondo --lint src test
clojure -M:test:nrepl --bind 127.0.0.1 --port 7888
clojure -M:mutate src/obsidian_knowledge/logic/notes.clj --mutate-all --test-command "clojure -M:test" --test-roots test/unit --no-coverage --max-workers 2
clojure -M:mutate src/obsidian_knowledge/plugin/index.clj --mutate-all --test-command "clojure -M:test" --test-roots test/unit --no-coverage --max-workers 2
clojure -M:mutate src/obsidian_knowledge/plugin/cli.clj --mutate-all --test-command "clojure -M:test" --test-roots test/unit --no-coverage --max-workers 2
```

The smoke test should create a synthetic temporary vault, run `index`, search it, read a note, inspect related notes and delete the temporary directory. Never use a real personal vault as a test fixture.
