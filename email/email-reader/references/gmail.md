# Gmail

Checked against the IMAP-backed `gmail` account (`imaps://imap.gmail.com`):

- Mailbox for every message: `[Gmail]/All Mail`. Spam and deleted mail live in their own mailboxes (`[Gmail]/Spam`, `[Gmail]/Bin`); labels appear as mailboxes.
- Over IMAP, prefix terms (`word*`) are accepted and sent as substrings. Only himalaya's Gmail API backend refuses prefixes and compares `date:` with the received date.
- `has:attachment` has no IMAP search key: filter by `:has-attachment` or `:parts` after reading.
- `in:` is not a query field on any backend: choose the mailbox instead.
- Page tokens are page numbers sent as strings.
