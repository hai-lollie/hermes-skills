# Staging MCP output

Use an `:mcp` provider only for an account reachable solely through MCP tools. Its descriptor names the tools: `{:type :mcp :mailbox "All Mail" :search-tool "..." :read-tool "..."}`.

1. Make the staging directory owner-only, even if it already existed, then create the private file before writing anything into it:

   ```bash
   umask 077
   staging="${HERMES_HOME:-$HOME/.hermes}/email-reader/staging"
   mkdir -p "$staging"
   chmod 700 "$staging"
   install -m 0600 /dev/null "$staging/<provider>.staged.json"
   ```

2. Call the search tool with the mailbox, query, `page-size` 50 and the consumer's `sort` (newest-first unless it asks for oldest-first). A staged provider returns pages in the order you staged them and ignores the command's `:sort`, so request the order you need here. Follow `nextPage` as `page-token` until it is null, keeping every page in order. Stop once the staged pages hold the consumer's cap (N envelopes). For a run resumed with `:after-envelope-id` or `:after-message-id`, count only the envelopes after that anchor: keep staging pages until N of them follow it, or history ends, and stage their reads too. Otherwise the reader asks for an unstaged page and reports `:search-failed`.
3. Call the read tool once per envelope ID from the same mailbox. Never reuse numeric IDs across mailboxes.
4. Write `{"pages": [<search outputs in order>], "reads": [<read outputs>]}` to the file, unchanged.
5. Run `clojure -X:run :provider :<id> :staged-file '"<file>"' :max-envelopes N`, with the same cap N. The command refuses a file that group or others can read, normalizes the messages, and deletes the staged file whatever the outcome.

## Resuming a capped MCP run

The staged file is gone after each run, so a resume needs a new one. Stage the search pages again in order, starting from the first page and continuing past the page named by `:resume`'s `:page-token` until the next batch of N envelopes is covered. Stage the reads for that batch. Then run the command with the same N plus `:page-token` and `:after-envelope-id` copied from `:resume`, each quoted as an EDN string for the shell (`:page-token '"2"'`).
