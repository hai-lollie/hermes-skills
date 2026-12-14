# Approved newsletter actions

Use this procedure only after an explicit selection in the weekly report chat. The scheduled scan itself never performs these actions.

## Map the selection exactly

1. Read the numbered report in the current chat. `1a` means unsubscribe campaign 1; `1b` means move the exact matched messages for campaign 1 to Trash. Record the opaque campaign ID printed beside that number.
2. Confirm the sender address and message list from that same report, but resolve actions only with the durable campaign ID. Never infer a campaign from rendered text, a newer email or a similar sender.
3. If the selection is ambiguous, ask one focused question and do nothing.

## Unsubscribe with the supplied link

1. Select the newest listed HTTPS unsubscribe URL for the chosen sender, preferring the `List-Unsubscribe` source when available. If no verified HTTPS link exists, explain that this option is unavailable instead of guessing.
2. Open that exact URL. Do not follow a different subscription-management link unless the user approves it separately.
3. Complete only a clearly labeled unsubscribe action for the selected subscription. Stop and ask on login, CAPTCHA, multiple list choices, unexpected forms or ambiguous outcomes. Never enter credentials or solve a CAPTCHA autonomously.
4. Require visible confirmation or another verifiable success signal. A page load alone is not proof of unsubscription.
5. Only after success, record `:resolve` with `:action :unsubscribe`. Report failures honestly and leave the campaign eligible for a later report.

## Move the approved messages to Trash

1. Re-run a read-only sender search immediately before mutation. Intersect the results with the approved envelope and RFC message identities from the report; never silently include new arrivals.
2. Resolve every selected message to its real source-folder identifier. Aggregate All Mail identifiers are not interchangeable with folder-local IMAP UIDs.
3. Exclude Sent, Drafts, Spam, Trash and flagged/starred messages. If any approved message cannot be revalidated, pause that message and report it separately.
4. Move only the approved identities to Trash using the provider's supported mutation adapter. Never permanently delete them.
5. Verify the source copies disappeared and the same identities are present in Trash. Aggregate views may continue to show trashed copies on some providers, so do not use aggregate absence as the success check.
6. Only after the whole batch or a clearly reported subset succeeds, record each verified outcome with `:resolve` using `:action :trash`. Do not record failed or skipped messages as resolved.
