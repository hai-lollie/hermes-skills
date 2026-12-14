# Proton Drive browser upload

Use this procedure for every entry in the private pending plan. Do not paste the plan into chat.

1. Open `https://drive.proton.me/` in the managed browser.
2. If sign-in is required, call the browser vault's `list` action and fill a matching Proton login. If none exists, stop and ask Lollie whether she wants a masked save-login prompt. Never request or accept a password or two-factor code in chat.
3. For each pending entry, create the folders represented by `remote-path` beneath the configured root if they do not already exist. Preserve the year and `shopping` or `health` segment exactly.
4. Upload the PDF from `local-path` using the exact filename in `remote-path`. Do not overwrite an existing file. Stop for review if the same path already exists, because it may be a completed upload or a partial prior attempt.
5. Verify the exact filename in its destination folder. When the web app exposes file size, compare it with the local PDF size. If verification is unavailable, leave the entry pending and report the limitation.
6. Only after verification, run the `ack` command from [command.md](../command.md) with the entry's `fiscal-id`, `:destination-confirmed true`, the current ISO-8601 timestamp and the local byte size. Read the updated state or pending count to confirm acknowledgement succeeded.
7. Continue with the next pending entry. Report only uploaded, pending, challenge and error counts in chat or cron output.

A missing vault entry, sign-in challenge or unverifiable destination blocks only the affected upload. It must never cause an acknowledgement.
