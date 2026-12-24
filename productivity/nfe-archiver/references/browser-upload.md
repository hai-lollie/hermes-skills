# Proton Drive browser upload

**Fallback only.** `deliver` uploads and verifies with the Proton Drive CLI. Use this procedure only for plan entries whose `:delivery-status` is `:browser-required` (CLI missing, signed out or disabled); leave `:ignored` and `:needs-review` entries alone. Do not paste the pending plan into chat.

1. Open `https://drive.proton.me/` in the managed browser.
2. If sign-in is required, call the browser vault's `list` action and fill a matching Proton login. If none exists, stop and ask the user whether they want a masked save-login prompt. Never request or accept a password or two-factor code in chat.
3. Treat `remote-path` as the complete path from the Drive root. Create only its missing parent folders, preserving the year and `shopping` or `health` segment exactly. Never prepend the configured root a second time.
4. Apply the pending entry's `override` policy before uploading. With `override false`, ignore an existing destination without accepting an overwrite alert and leave it pending unless its remote SHA-256 matches the plan. With `override true`, download and compare SHA-256 checksums: treat identical content as already uploaded, store only different content, and stop for review when the remote checksum is unavailable. Upload from `local-path` only when the policy returns `store`.
5. Verify the exact filename in its destination folder and require the remote SHA-256 to match the pending entry. Filename or byte size alone is never sufficient, especially for an ignored upload. If verification is unavailable, leave the entry pending and report the limitation.
6. Only after verification, run the `ack` command from [command.md](../command.md) with the entry's `fiscal-id`, `sha256`, `remote-path`, `:destination-confirmed true`, the current ISO-8601 timestamp and the local byte size. Read the updated state or pending count to confirm acknowledgement succeeded.
7. Continue with the next pending entry. Report only uploaded, pending, challenge, cleanup-failure and error counts in chat or cron output.

A missing vault entry, sign-in challenge or unverifiable destination blocks only the affected upload. It must never cause an acknowledgement.

## Live-verified UI details

- Drive can redirect to `https://account.proton.me/authorize`. Keep separate vault entries for `https://drive.proton.me` and `https://account.proton.me` when required by the live origin.
- Open a folder by selecting its row and pressing Enter. A single JavaScript click alone may not navigate.
- Drive exposes multiple hidden file inputs. The live upload succeeded through the first multi-file input with CDP `DOM.setFileInputFiles`; the single-file inputs did not start a transfer.
- Before uploading, create a private staging copy or hard link of `local-path` whose filename is the basename of `remote-path`. Upload that staging file so Drive sees the planned name rather than the runtime UUID. With `override true`, compare the remote SHA-256 before choosing replacement in a duplicate alert; cancel when it matches or is unavailable. Delete the staging path after the transfer.
- Uploading preserves the source filename. If the staging procedure is unavailable, rename the uploaded file afterward when the runtime name differs from the planned NFe name. Submit the rename dialog's own last `Rename` button, not the toolbar button with the same label. If that rename raises a duplicate alert, compare the planned destination's remote SHA-256 with the plan: cancel and delete the runtime-named upload when it matches, when the checksum is unavailable, or when `override` is false. With `override true` and different content, choose replacement, verify the resulting remote checksum, then remove any leftover runtime-named copy before acknowledgement.
- Verify the visible filename and remote SHA-256, then acknowledge and repeat the sweep to confirm the archived document stays out of the outbox. Filename or size alone is not verification.
