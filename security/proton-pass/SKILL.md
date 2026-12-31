---
name: proton-pass
description: "Use when a task needs credentials. Read them via pass-cli."
---

# Proton Pass

## When to Use

Use whenever a tool or website needs a password, app password, API key or one-time code. Proton Pass, read through `pass-cli` with an AI agent token, is the standing credential source. Other skills inject this one as their credential dependency.

## Secret handling

- The Personal Access Token (PAT, `pst_<token>::<key>`) lives only in the password-store entry `hermes/proton-pass-pat`. Never put it in chat, memory, skills, command arguments, logs or files.
- Proton's token screen gives the PAT inside a copy-paste agent prompt. Ask the user to store only the token first, then send the prompt without it:

  ```zsh
  pass insert -f hermes/proton-pass-pat
  ```

- If a PAT reaches chat or an attachment, say it is exposed and recommend revoking it; the user decides. Delete the attachment under `~/.hermes/attachments/` and scrub shell history lines containing `pst_` when asked. Never copy a token from chat into a command.
- Never print a secret field. This skill's commands print only outcomes such as `{:filled :password}`.
- Never type a secret with `fill_input` or any tool that puts the value in the transcript. Use the `fill` and `fill-card-code` commands below, which type from Proton Pass into the page without the value entering the transcript.
- Do not create, update or trash items unless the user asked for that specific change.

## Platform

Linux only: every `pass-cli` call runs under `setsid`, and the runner stops and confirms the whole process group with `pgrep` after each call. Finding the managed browser reads `/proc/net/tcp` and `/proc/net/tcp6`.

## Session

The skill keeps an isolated session in `${HERMES_HOME}/pass-cli-session` (mode 0700). Before every read it runs `pass-cli info`; when the session expired (sessions last about 2 hours), it runs `logout --force` and logs in again with the PAT passed only through `PROTON_PASS_PERSONAL_ACCESS_TOKEN`. A failed read renews the session once and retries once, then refuses without echoing pass-cli's output. An empty field reads as absent (nil) on either attempt.

Check it:

```bash
clojure -X:run :command :status
```

`{:session :active}` or `{:session :renewed}` means ready. `:secret-unavailable` means the PAT entry is missing from the password store; `:session-unavailable` means the stored token is revoked or expired. In both cases ask the user to create or renew the token and store it with `pass insert -f hermes/proton-pass-pat`.

## Password-blind browser sign-in

Before opening a fresh sign-in session, check Hermes's shared browser for an existing authenticated session. Named isolated sessions and the user's everyday browsers do not share cookies automatically, so a fresh session does not represent every reusable login.

Open the sign-in page in Hermes's managed browser first, read the live DOM for the field selector, then fill one step at a time:

```bash
clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :identifier \
  :selector '"#username"' :page-origin '"https://account.proton.me"' :purpose '"<why the sign-in is needed>"'
```

Steps are `:identifier` (username, falling back to email), `:password` and `:one-time-code` (the login's current TOTP code). `:purpose` is required (at most 200 characters). The command first refuses with `:invalid-setting` when the configured `:origin-rules` is malformed, before it reads anything or touches the browser (see below). Then it:

1. finds the user's newest managed browser that is still running, refusing with `:browser-not-found` when there is none (a configured `:devtools-endpoint` is used as given instead; with `:remote-browser`, only the remote browser its file names is used, see "Filling on a remote browser"), and chooses its open tab whose origin equals `:page-origin`;
2. refuses with `:origin-mismatch` unless both the page URL and the document's real origin (`securityOrigin`) share an exact origin with one of the item's URLs (default ports are implicit), reading both from the browser's frame tree rather than from page scripts; a sandboxed page has an opaque origin and is refused even when its URL matches. Only when the user's configuration sets `:origin-rules {:www-variant true}` (off in the public configuration) does an eligible item URL also allow its www variant: the same `https` origin on the same port, with the one leading `www.` label removed from the host, or added when the host has none. An item URL is eligible only when it is `https`, its port is the default or between 1 and 65535, and its host is a name of two or more labels written in ASCII, punycode included, without a trailing dot and at most 253 characters long, as its variant must be: never an IP address, a single-label host such as `localhost`, or a name spelled in Unicode. Removing `www.` must leave two or more labels, and a host that already starts with `www.` never gains a second one. The README section "The www variant" has the table of accepted and refused pairs. Every other host, scheme and port is still refused, and the command takes the rule from the configuration it loads, never from an argument of its own;
3. refuses with `:field-not-found` before reading any secret when the selector matches nothing;
4. reads the secret with a specific `PROTON_PASS_AGENT_REASON`;
5. refuses with `:credential-missing` when the item has no value for the step (an empty or absent value; a password made of spaces is a real value and is filled unchanged);
6. inserts the secret from a fresh isolated world (`Page.createIsolatedWorld`), which shares the DOM but not the page's JavaScript, so page scripts cannot replace the built-ins the check relies on. One function on that world's handle to the current document re-checks the URL origin and the document's real origin (`window.origin`) against the same allowed origins, finds the field, confirms the field took focus (`:focus-failed` otherwise) and inserts the text in a single task. The secret enters only the isolated world, and only reaches the field after the check passes. A navigation can neither interleave nor redirect it: a replaced document destroys the world and the call fails. A navigation that lands while the secret is being read is different: the secret is then sent into the new document's isolated world, in that site's renderer process, before the check there refuses it. Page scripts cannot read isolated-world arguments, so only a compromised renderer could use it; fill only on a settled sign-in page.

On `:origin-mismatch`, stop filling: a phishing page causes it too. Read only the item's website URLs with `login-urls!` (ready command: [references/item-website-urls.md](references/item-website-urls.md)) and compare them with the final sign-in origin after redirects. Before suggesting any change to the item, confirm that this exact origin belongs to the intended identity provider with evidence independent of the sign-in flow, such as the provider's official documentation reached without following links from the page. Starting again from a website URL saved in the item is not proof: that site can redirect to an attacker's origin, for example through an open redirect. The page's look, its text and the link or redirect that led there prove nothing either. If you cannot confirm it, tell the user the origin is unverified and do not suggest adding it. Once confirmed, show the user the exact origin and how you confirmed it, and let them decide whether to add it to the item; adding only the destination or support-site origin cannot authorize a fill on the identity provider's origin.

When the refused origin is the www variant of an eligible item URL, as step 2 above defines both (the item is saved for `https://example.com` and the form is on `https://www.example.com`, or the reverse), the skill has a setting for that pair: `:origin-rules {:www-variant true}` in the user's `config.local.edn`, described under "The www variant" in the README. The setting helps only for such a pair. It changes nothing when the item URL is `http`, an IP address, a single-label host or a name spelled in Unicode, when the ports differ, or when the page has a second `www.` in front of a host that already starts with one (`https://www.www.example.com` for an item saved on `https://www.example.com`): do not suggest it there. Turning it on is the user's decision, never yours. Do not edit the configuration to switch it on, do not point `:config` at another configuration to get it, and do not try to pass it on the command line: `fill` has no argument for it and ignores an `:origin-rules` one. Tell the user which two origins differ, that the setting exists, and what it loosens: it applies to every login item at once and lets a secret saved for one of the two hosts be typed on the other, so it relies on both hosts belonging to the same owner. The alternative is adding the second origin to that one item, after the confirmation described above. The `www.` case is still an `:origin-mismatch` like any other until the user has chosen: a look-alike host is not made safe by containing `www`.

On `:invalid-setting`, stop: the refusal's `:setting` names the configuration key at fault. For `:origin-rules`, the user's configuration holds something other than a map, or a `:www-variant` that is neither `true` nor `false` (a quoted `"true"`, a number, `nil`). The command refuses it instead of guessing, before it reads anything from Proton Pass or touches the browser. Report the named setting to the user and let them correct it. Never edit their configuration, never choose `true` or `false` for them, and do not point `:config` at another configuration to get past it. `status`, `discover` and `fill-card-code` do not read this setting and still work.

Item titles are exact and Unicode punctuation matters. A wrong title makes the read fail twice and returns `:credential-unavailable`, without pass-cli's own message. Run `discover` for the vault and compare the stored title exactly, including straight versus curly apostrophes. If the title matches, check the vault name and the token's access, which return the same reason. Do not ask the user to edit URLs until the exact-title item read succeeds.

On `:focus-failed` for a visible, enabled field, first activate the sign-in target tab when another OAuth popup or background tab has focus, then call `document.querySelector(selector).focus()` and verify both `document.hasFocus()` and `document.activeElement` before retrying once. Coordinate clicks can hit overlapping controls or leave another input active; DOM focus on an inactive tab can leave the body or the wrong input active.

Before submitting, read back how many characters the field holds (its length or digit count, never its text). `{:filled ...}` only says that the browser accepted the insert: a masked or numeric field can drop the text and stay empty, for example when an item without a username falls back to its email on a field that wants a taxpayer or phone number. Submitting an empty field wastes the attempt and any human check it opens. When the field is empty, look at the shape of the item's `username` through `field!` (length, digits, letters, printed without the value); if it is absent or of the wrong kind, ask the user to save the right identifier as the item's username, never in chat, then fill again and count again.

Submit with a coordinate click and verify navigation yourself. Scroll the submit button into view first (`scrollIntoView({block:'center'})`, then re-read its rectangle): the managed viewport is short, and a click on coordinates below it does nothing without any error. Proton's six-box two-factor form takes the whole code through `#totp` and submits by itself, so check the URL before clicking Authenticate. A CAPTCHA or human verification is the user's to solve.

## Card security code at checkout

When a checkout asks for the security code of a card saved in Proton Pass, fill it with `fill-card-code`; never read the code into the transcript or type it with another tool. Payment providers put the card fields in a frame served from their own origin, inside the shop's page.

1. Ask the user which saved card to use and confirm its last four digits; never guess the card.
2. Open the checkout in the managed browser. Take `:page-origin` from the checkout page the user is paying on, `:field-origin` from the `src` of the payment provider's card field frame on that page, and `:selector` from the field inside that frame.
3. Run:

   ```bash
   clojure -X:run :command :fill-card-code :vault '"<vault>"' :item '"<card item>"' :card-ending '"<last four digits>"' \
     :page-origin '"https://shop.example"' :field-origin '"https://fields.example"' \
     :selector '"#securityCode"' :purpose '"<why the payment is made>"'
   ```

The command checks `:purpose` (at most 200 characters), the four-digit `:card-ending`, and that `:field-origin` and every `:page-origin` value are absolute URLs (`:invalid-origin`, with `:field` naming the key at fault, otherwise) before reaching the browser or the vault. It then looks among the browser's own DevTools targets (the same browser checks as the sign-in fill) for exactly one frame on `:field-origin` whose parent is a page on one of the `:page-origin` values, and refuses with `:card-field-not-found` and the number found when there is none or more than one. In that frame it checks that both the frame's URL and its document's real origin (`securityOrigin` in the browser's frame tree) are `:field-origin` (`:origin-mismatch` otherwise; a sandboxed frame has an opaque origin and is refused even though its URL matches), that the frame has at least one parent page and that every frame and page above it, up to the top-level page, is on one of the `:page-origin` values (`:parent-origin-mismatch` with the first other origin otherwise), and the field (`:field-not-found` when the selector matches nothing) before reading the card item with the audit reason `Fill the card security code: <purpose>`. It refuses with `:wrong-card` unless the card number ends in `:card-ending`, and with `:credential-missing` when the card has no security code. The code is inserted from an isolated world that re-checks, in the same task, the frame's URL origin, its document's real origin and the origin of every frame and page above it (`:origin-mismatch` or `:parent-origin-mismatch` otherwise). It prints only `{:filled :card-code, :card-ending "<last four digits>"}`.

Before filling:

- Close other tabs on the checkout origin. The frame is chosen among every page the browser has open on a `:page-origin` value, not only the tab you are working in; two matching frames are refused with `:card-field-not-found`.
- Fill only on a settled checkout page, with the payment form loaded and nothing redirecting or reloading. If the card frame navigates to another site while the vault is read, the code is sent into that site's renderer process, inside Hermes's isolated world, before the in-document check refuses it. Page scripts cannot read isolated-world arguments, so only a compromised renderer could use it. The sign-in fill has the same window.

On `:invalid-origin`, pass absolute origins such as `https://fields.example`. On `:card-field-not-found`, wait for the payment form to load and check both origins against the live page; with more than one match, close the other checkout tabs. On `:origin-mismatch`, the card field is not an ordinary document on `:field-origin`, for example a sandboxed frame: stop and do not fill this checkout. On `:parent-origin-mismatch`, a frame or page between the card field and the top of the tab is not on a checkout origin: the checkout changed origin, or other content (an ad or a user-content frame on a sibling host) wraps the card field. Stop and reload the checkout from its real site. On `:wrong-card`, ask the user which card to use; never retry with other digits on your own. Submitting the payment stays the user's decision unless they asked you to complete it.

## Filling on a remote browser

Use this only when the user asked you to work in a remote browser, such as a cloud browser session, and its host is listed in the skill's `:remote-browser` `:hosts` (empty in the public configuration). The session must offer one `wss://` DevTools address for the whole browser.

1. Tell the user, before the first fill in a session, that the secret will be typed on the provider's machine and that the skill cannot prove the remote browser is theirs. Only the listed host and its TLS certificate are checked.
2. Write the session's address into a file only the user can reach, without printing it. The address is a credential: it usually carries the session's access token, so never put it in a command argument, the transcript, a log, memory or a skill.

   ```bash
   dir="${HERMES_HOME:-$HOME/.hermes}/local/proton-pass"
   mkdir -p "$dir" && chmod 700 "$dir"
   rm -f "$dir/remote-browser"
   (umask 077 && set -o noclobber && <command that prints the wss:// address> > "$dir/remote-browser")
   ```

3. Open the page in that remote session, read the live DOM for the selector, then add `:remote-browser` with the file's path to `fill` or `fill-card-code`. Everything else is as in the sections above:

   ```bash
   clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :password \
     :selector '"#password"' :page-origin '"https://account.example"' :purpose '"<why the sign-in is needed>"' \
     :remote-browser "\"$dir/remote-browser\""
   ```

4. Delete the address file when the session ends.

A command that carries `:remote-browser` never uses the local browser instead, whatever the value: an empty, `nil` or non-path value is refused with `:remote-browser-file-unreadable`. Before any connection and any vault read, it refuses an address file that is a link, not a regular file, not owned by the user or accessible to group or others, or whose directory is not the user's or is writable by group or others (`:remote-browser-file-not-private`), a missing or unreadable one (`:remote-browser-file-unreadable`), a file larger than 4096 bytes or an address that is not `wss://` (`:invalid-remote-browser`) and a host that is not listed (`:remote-browser-not-allowed`, with `:host`). A host matches exactly, in any letter case and on any port; a subdomain is another host.

On `:remote-browser-not-allowed`, stop. Never add a host to the configuration on your own: show the user the host and let them decide, because a listed host is trusted with every secret filled there. On `:browser-unreachable` (the socket did not open within five seconds; `:failure` names the error class), the session has usually ended: start a new one and write its address again. On `:remote-browser-file-not-private`, delete the file and write it again as in step 2; if others could have read it, end that browser session and start a new one, because the address is a credential. On `:page-not-found`, open the sign-in or checkout page in the remote session first. On `:devtools-error`, a remote browser reports only the command's `:method` and numeric `:code`, never its own error text. `:method` names the step that failed, nothing more: with `Target.attachToTarget` the tab may simply have closed after it was listed, so check that the page is still open in the session and retry once before starting a new session; with `Target.getTargets` and no `:code`, the address did not answer as a browser-level DevTools socket. The origin refusals of the sections above apply unchanged.

Remote commands cross the network, so more time passes between reading the secret and inserting it. Fill only on a settled page, and close other tabs on the same origin in that session.

## Reading items for other tools

Library callers build credentials with `proton-pass.plugin.pass-cli/pass-cli` and call `field!`, `one-time-code!`, `login-urls!` or `card!` with a reason. `card!` returns only a card item's last four digits and security code (`{:ending "1111" :security-code "..."}`), never the full number. `field!` returns nil for an empty field (pass-cli's `Field does not exist`), so callers can fall back, for example from username to email. Every reason must be specific and at most 300 characters. For discovery without secrets, run `clojure -X:run :command :discover` (vault names) or add `:vault '"<vault>"'` (item titles and types). It uses the skill's resolved session, so it honours a `:session-dir` override, unlike bare `pass-cli` commands.

See [README.md](README.md) for configuration and fallbacks and [command.md](command.md) for exact commands.
