# himalaya provider

`{:type :himalaya :account "<name>" :mailbox "<mailbox>"}` runs the [himalaya](https://github.com/pimalaya/himalaya) CLI with the shared `:himalaya` settings (`:command`, `:timeout-ms`, `:page-size`).

- Search: `himalaya envelope search --account A --mailbox M --page-size N --sort newest-first --json [--page-token T] -- <terms>`. Exit status 3 means a partial listing: its envelopes are kept and its `errors` become `:envelope-unreadable` gaps.
- Read: `himalaya message read --account A --mailbox M --json <id>`. No `--seen`, so flags stay as they were. A read whose `id` or `messageId` differs from its envelope, or that names no sender, is refused.
- Attachment: `himalaya attachment download --account A --mailbox M --stdout --json <id> <part-id>`, base64 decoded.
- Output contracts: `himalaya json-schema himalaya-envelope-search`, `himalaya-message-read`, `himalaya-attachment-download`.
- `nextPage` is a string token or null and is passed back as `--page-token`. Envelope IDs are mailbox-local: never reuse them across mailboxes.
