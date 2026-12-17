# Proton Mail

Checked against the `proton` account, which reads Proton Mail Bridge over local IMAP:

- Mailbox for every message: `All Mail`.
- `has:attachment` is refused (`search-unsupported`: IMAP SEARCH has no attachment key). Filter by `:has-attachment` or `:parts` after reading.
- `in:` is not a query field on any backend (`search-invalid`): choose the mailbox instead.
- Text terms go to the server as IMAP SEARCH substrings.
- Many messages arrive with an HTML body only (`:text` nil): read `:html` when `:text` is blank.
