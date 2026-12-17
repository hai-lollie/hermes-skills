# Proton Mail

Checked against the `proton` account, which reads Proton Mail Bridge over local IMAP:

- Mailbox for every message: `All Mail`.
- `has:attachment` is refused (`search-unsupported`: IMAP SEARCH has no attachment key). Filter by `:has-attachment` or `:parts` after reading.
- `in:` is not a query field on any backend (`search-invalid`): choose the mailbox instead.
- Text terms go to the server as IMAP SEARCH substrings.
- Many messages arrive with an HTML body only (`:text` nil): read `:html` when `:text` is blank.
- Bridge can close the IMAP connection (`IMAP server closed the connection`) partway through a long run of fresh himalaya sessions; on 2026-12-17, 256 of 643 reads in one run failed this way, while a 100-read run had none. `:retry` handles this. A `Mail command failed` gap left after every attempt means the read failed in this run. It may be a longer Bridge outage that later recovers, so the next run can still succeed.
