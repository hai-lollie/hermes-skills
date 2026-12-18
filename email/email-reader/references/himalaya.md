# himalaya provider

`{:type :himalaya :account "<name>" :mailbox "<mailbox>"}` runs the [himalaya](https://github.com/pimalaya/himalaya) CLI with the shared `:himalaya` settings (`:command`, `:timeout-ms`, `:page-size`).

- Search: `himalaya envelope search --account A --mailbox M --page-size N --sort newest-first --json [--page-token T] -- <terms>`. Exit status 3 means a partial listing: its envelopes are kept and its `errors` become `:envelope-unreadable` gaps. Each gap carries `:envelope-id` (may be nil: himalaya prints `null` when the ID is unknown) and `:page-token`, the token that listed its page (nil for the first page), so a consumer can count a page's gaps once across retries and resumes. On real Proton mail the named envelope may also be listed on the same page and read normally.
- Read: `himalaya message read --account A --mailbox M --json <id>`. No `--seen`, so flags stay as they were. A read whose `id` or `messageId` differs from its envelope, or that names no sender, is refused.
- Attachment: `himalaya attachment download --account A --mailbox M --stdout --json <id> <part-id>`, base64 decoded.
- Output contracts: `himalaya json-schema himalaya-envelope-search`, `himalaya-message-read`, `himalaya-attachment-download`.
- `nextPage` is a string token or null and is passed back as `--page-token`. Envelope IDs are mailbox-local: never reuse them across mailboxes.
- A page token himalaya does not know fails with exit 1, empty stderr, and JSON on stdout: `{"envelopes": [], "nextPage": null, "error": "Invalid page token ...", "code": "page-token-invalid"}`. The provider recognizes that `code`, marks the failure as a refused page token (`:page-token-rejected? true` on the `:search-failed` gap) and does not retry it. A numeric token past the last page is not refused: it exits 0 with an empty page and a null `nextPage`.
- A failed command keeps its stdout and stderr in the exception data only, to classify the failure. Gaps carry the exception message alone, so neither output is ever printed or stored.
