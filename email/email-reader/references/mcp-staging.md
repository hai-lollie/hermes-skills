# Staging MCP output

Use an `:mcp` provider only for an account reachable solely through MCP tools. Its descriptor names the tools: `{:type :mcp :mailbox "All Mail" :search-tool "..." :read-tool "..."}`.

1. Create the private file before writing anything into it:

   ```bash
   umask 077
   staging="${HERMES_HOME:-$HOME/.hermes}/email-reader/staging"
   mkdir -p "$staging"
   install -m 0600 /dev/null "$staging/<provider>.staged.json"
   ```

2. Call the search tool with the mailbox, query, `page-size` 50 and `sort` newest-first. Follow `nextPage` as `page-token` until it is null, keeping every page in order. Stop at the consumer's cap; the unstaged next page is reported as a gap.
3. Call the read tool once per envelope ID from the same mailbox. Never reuse numeric IDs across mailboxes.
4. Write `{"pages": [<search outputs in order>], "reads": [<read outputs>]}` to the file, unchanged.
5. Run `clojure -X:run :provider :<id> :staged-file '"<file>"'`. The command refuses a file that group or others can read, normalizes the messages, and deletes the staged file whatever the outcome.
