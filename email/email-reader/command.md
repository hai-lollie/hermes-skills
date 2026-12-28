# Email Reader command reference

Run commands from the skill directory. Outputs hold mail content: keep them private, never paste them into chat or cron reports, and delete them once consumed.

## Collect

```bash
clojure -X:run :provider :proton :query-terms '["subject:nfe" "date:30d"]'
```

Options:

- `:provider`: a provider ID from the merged config (required).
- `:query-terms`: himalaya query terms, passed after `--` (default none).
- `:sort`: `:newest-first` (default) or `:oldest-first`. A staged `:mcp` provider ignores it and keeps the staged page order, so stage the pages in the order you need (see [references/mcp-staging.md](references/mcp-staging.md)).
- `:max-envelopes` (default 500) and `:max-pages` (default 100).
- `:page-token`, `:after-envelope-id` and `:after-message-id`: copy them from the `:resume` of a capped run, unchanged, as EDN strings quoted for the shell: `:page-token '"2"' :after-envelope-id '"4242"'`. Unquoted, `"2"` reaches the CLI as the number 2. Omit an option whose value is nil. An `:mcp` provider needs a new staged file for the resumed run (see [references/mcp-staging.md](references/mcp-staging.md)).
- `:after-message-id`: resume after the envelope whose RFC Message-ID matches, checked on the first page read (use with `:page-token`). Unlike `:after-envelope-id`, it never matches a provider ID, so it survives mailbox renumbering. Given both, the envelope must match the ID and, when it lists a Message-ID, that one too. Quote it as EDN for the shell: `:after-message-id '"<id@example.invalid>"'`.
- `:until-message-id`: stop just before the envelope whose RFC Message-ID matches, on any page, quoted the same way. Use it with `:newest-first` to read only mail newer than the last processed message. The summary then has `:anchor-reached? true`. If history ends first, a `:stop-anchor-missing` gap says the anchor is gone (deleted, moved, or outside the query window). Every listed message was still read, but some were processed before, so deduplicate by Message-ID.
- `:staged-file`: the agent's private staged MCP output, for `:mcp` providers. It is deleted after the run, on success or failure.
- `:output`: a target file. Relative paths resolve against `:staging-dir`, so a bare name lands inside it, while `..` can point outside it. The default is a new file in `:staging-dir`. It must differ from `:staged-file`, and it is always created owner-only.
- `:config`: another `config.edn` (default `config.edn`; its sibling `config.local.edn` merges in).

The printed summary holds `:provider`, `:output`, `:messages` (a count), `:gaps`, `:resume`, `:anchor-reached?` and `:history-exhausted?`. The output file is JSON: `{"messages": [...], "gaps": [...], "resume": ..., "anchor-reached?": ..., "history-exhausted?": ...}`. A `:search-failed` gap on a later page (a `:page-token` was given) carries `:page-token-rejected? true` when the provider refused the *page token* itself, rather than an outage or an expired account token: a `:himalaya` provider recognizes himalaya's `page-token-invalid` error code on stdout (see [references/himalaya.md](references/himalaya.md)), and a `:command` provider recognizes stderr or stdout saying the page token is bad, invalid, expired or rejected. A refused page token is never retried.

## Test, lint and mutate

```bash
clojure -M:test
clj-kondo --lint src test
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  clojure -M:mutate src/email_reader/logic/pagination.clj --mutate-all \
    --test-command "bash $H" --test-roots test/unit,test/integration --no-coverage --max-workers 4
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes.

Start a REPL for development with `clojure -M:nrepl --port 7891`.
