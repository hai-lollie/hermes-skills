# Email Reader command reference

Run commands from the skill directory. Outputs hold mail content: keep them private, never paste them into chat or cron reports, and delete them once consumed.

## Collect

```bash
clojure -X:run :provider :proton :query-terms '["subject:nfe" "date:30d"]'
```

Options:

- `:provider`: a provider ID from the merged config (required).
- `:query-terms`: himalaya query terms, passed after `--` (default none).
- `:max-envelopes` (default 500) and `:max-pages` (default 100).
- `:page-token` and `:after-envelope-id`: copy them from the `:resume` of a capped run, unchanged, as EDN strings quoted for the shell: `:page-token '"2"' :after-envelope-id '"4242"'`. Unquoted, `"2"` reaches the CLI as the number 2. Omit an option whose value is nil. An `:mcp` provider needs a new staged file for the resumed run (see [references/mcp-staging.md](references/mcp-staging.md)).
- `:staged-file`: the agent's private staged MCP output, for `:mcp` providers. It is deleted after the run, on success or failure.
- `:output`: a target file. Relative paths resolve against `:staging-dir`, so a bare name lands inside it, while `..` can point outside it. The default is a new file in `:staging-dir`. It must differ from `:staged-file`, and it is always created owner-only.
- `:config`: another `config.edn` (default `config.edn`; its sibling `config.local.edn` merges in).

The printed summary holds `:provider`, `:output`, `:messages` (a count), `:gaps`, `:resume` and `:history-exhausted?`. The output file is JSON: `{"messages": [...], "gaps": [...], "resume": ..., "history-exhausted?": ...}`.

## Test, lint and mutate

```bash
clojure -M:test
clj-kondo --lint src test
clojure -M:mutate src/email_reader/logic/pagination.clj --mutate-all \
  --test-command "clojure -M:test" --test-roots test/unit,test/integration --no-coverage --max-workers 4
```

Start a REPL for development with `clojure -M:nrepl --port 7891`.
