# Approved newsletter actions

Use this procedure only after an explicit selection in the weekly report chat. The scheduled scan itself never performs these actions.

## Map the selection exactly

1. Read the numbered report in the current chat. `1a` means unsubscribe campaign 1; `1b` means move the exact matched messages for campaign 1 to Trash. Record the opaque campaign ID printed beside that number.
2. Run `:pending` and retain the matching report snapshot, including envelope and RFC message identities, for every selected action. Keep it pending throughout action verification.
3. Confirm the sender address and message list from that same snapshot, but resolve actions only with the durable campaign ID. Never infer a campaign from rendered text, a newer email or a similar sender.
4. A campaign may be approved for both unsubscribe and Trash. Track those as separate approved actions and separate verification results; never treat one recorded resolution as evidence that the other action completed. Durable state keeps one resolution per campaign, and a verified unsubscribe always wins: it replaces an earlier Trash, and a Trash resolved after it prints `{:resolved true}` but changes nothing. The state therefore cannot prove both, so report both results in the chat before acknowledging. Acknowledge the report only after both actions are verified, `:resolve` was run for each and both results were reported.
5. If the selection is ambiguous, ask one focused question and do nothing.

## Unsubscribe with the supplied link

1. Select the newest listed HTTPS unsubscribe URL for the chosen sender, preferring the `List-Unsubscribe` source when available. If no verified HTTPS link exists, use the Proton reply fallback below instead of guessing.
2. Open that exact URL. Do not follow a different subscription-management link unless the user approves it separately.
3. Complete only a clearly labeled unsubscribe action for the selected subscription. Stop and ask on login, CAPTCHA, multiple list choices, unexpected forms or ambiguous outcomes. Never enter credentials or solve a CAPTCHA autonomously.
4. Require visible confirmation or another verifiable success signal. A page load alone is not proof of unsubscription.
5. Only after success, record `:resolve` with `:action :unsubscribe`. Report failures honestly and leave the campaign eligible for a later report.

### Requests, pages and what counts as proof

These notes help with steps 2 to 5 and never widen the approval.

- **One-click links are a POST.** Only when the original message carries the header `List-Unsubscribe-Post: List-Unsubscribe=One-Click`, send its `List-Unsubscribe` HTTPS URL as `POST` with the form body `List-Unsubscribe=One-Click`, without the header's name ([RFC 8058](https://www.rfc-editor.org/rfc/rfc8058)). The scan does not keep that header, so look it up read-only and print nothing else from the message. A URL's name or a 404 answer to GET does not make a link one-click: never POST to a guess.
- **Evidence.** A 2xx answer to such a POST is a success signal even with an empty body: report it as accepted by the sender, and say confirmed only when a page states it. A 202 answer means the work is still pending: report it and leave the campaign unrecorded. A 2xx answer to a GET is only a page load. Anything else is unverified: record nothing and say so.
- **Empty answers.** A 204 or 304 answer aborts browser navigation (`ERR_ABORTED`, a stale or `about:blank` tab). That looks like a tool failure and proves nothing.
- **Forms.** After a click, read the rendered page again for an explicit success sentence. An "unsubscribe from all" form that reaches beyond the selected subscription needs its own explicit approval before you submit it, even when it is the only choice.
- **Scope.** Report what the confirmation names: one list, one notification type or all mail from the sender. `:resolve` with `:unsubscribe` hides the whole sender from later reports, so when only one of its lists was removed, tell the user and ask before recording it.
- Never bypass a TLS certificate error, and never rewrite a dead link into a guessed one.

## Proton reply fallback

Proton's official spam guidance says that when no unsubscribe link is available, you can try responding to the email with the word "unsubscribe": [How to avoid receiving spam in Proton Mail](https://proton.me/support/avoid-spam). Proton also documents its built-in unsubscribe routine and Mailing lists view: [How to unsubscribe from newsletters](https://proton.me/support/auto-unsubscribe) and [Managing newsletters in Proton Mail](https://proton.me/support/mail-newsletters-view).

If no verified HTTPS link exists, prepare a reply to the original newsletter sender with the single word `Unsubscribe`, matching the email language when appropriate. Show that exact draft and obtain separate explicit approval before sending it. Never send the reply during a scan or without that approval. Effectiveness varies by sender, so sending is not proof of removal. After a sender or provider confirmation verifies removal, record `:action :unsubscribe` with `:verification-method :verified-reply`; otherwise leave the campaign eligible for a later report.

## Move the approved messages to Trash

1. Re-run a read-only sender search immediately before mutation. Intersect the results with the approved envelope and RFC message identities from the report; never silently include new arrivals.
2. Resolve every selected message to its real source-folder identifier. Aggregate All Mail identifiers are not interchangeable with folder-local IMAP UIDs.
3. Exclude Sent, Drafts, Spam, Trash and flagged/starred messages. If any approved message cannot be revalidated, pause that message and report it separately.
4. Move only the approved identities to Trash using the provider's supported mutation adapter. Never permanently delete them.
5. Verify the source copies disappeared and the same identities are present in Trash. Aggregate views may continue to show trashed copies on some providers, so do not use aggregate absence as the success check.
6. On retry, before steps 1 to 3, search the approved message's own provider for the sender in Trash, read-only. A message already in Trash counts as satisfied only when its RFC Message-ID is not blank and equals the one in the report snapshot, its provider, subject and date agree with the snapshot, it is the only match, and a read-only check of the message's source folder no longer finds that Message-ID. Check the real folder, not an aggregate view, which may still show trashed copies; if the source folder is unknown, the message is not satisfied. Envelope IDs change when a message moves, so do not match on them. Do not move satisfied messages again or pause them under step 3. Run steps 1 to 5 for the rest, including every message with a blank Message-ID or an ambiguous match; if step 3 cannot revalidate one, it stays paused and the batch stays partial. Preserve the previous run's results before retrying, so partial progress remains auditable.
7. Only after the complete approved batch succeeds, record the campaign with `:resolve` using `:action :trash`. Do not record a campaign-level resolution for a partial batch; report successful, failed and skipped identities separately instead.
8. After every selected action has been verified and recorded, report each result in the chat first, then run `:ack` with the exact report ID printed at the top of the retained report. If the chat does not deliver messages sent before the end of a turn (Hermes with `display.interim_assistant_messages: false`), send the results as the turn's final response, leave the report pending, and run `:ack` in the next turn, once the user has replied.

### himalaya recipe for a Trash batch

One way to carry out the steps above; every one of them still applies.

- List folders with `himalaya mailbox list --account A --json`, and each source folder with `himalaya envelope list --account A --mailbox F --page-size 200 --json`, following every `nextPage` with `--page-token`. The listing holds recipient addresses and unrelated mail: read it inside a script and print only the approved messages' results.
- Match locally on provider, sender, a Message-ID that, once trimmed, is not blank and occurs once, date and subject. The report cleaned its subjects, so clean the fresh one the same way first: replace every control or formatting character (Unicode `Cc` and `Cf`) with a space, reduce runs of whitespace to one space, and trim. Multi-sender OR searches can silently match the wrong set. A blank or repeated Message-ID stays paused.
- Skip virtual folders (All Mail, Starred, and `Labels/*` on Proton Bridge): moving from an aggregate or label view does not trash the source message.
- Move one batch per real folder: `himalaya message move --account A --from F --to Trash --json <uid...>`.
- Exit code 3 or a filled `errors` array, on a listing as well as a move, means the result is partial: a partial listing cannot prove that a message is gone.
- Verify by listing every source folder (no approved Message-ID left) and Trash (each one present with the same subject and date), never by counts.
