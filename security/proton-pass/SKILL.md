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
- Never type a secret with `fill_input` or any tool that puts the value in the transcript. Use the `fill` command below, which types from Proton Pass into the page without the value entering the transcript.
- Do not create, update or trash items unless the user asked for that specific change.

## Platform

Linux only: every `pass-cli` call runs under `setsid`, and the runner stops and confirms the whole process group with `pgrep` after each call.

## Session

The skill keeps an isolated session in `${HERMES_HOME}/pass-cli-session` (mode 0700). Before every read it runs `pass-cli info`; when the session expired (sessions last about 2 hours), it runs `logout --force` and logs in again with the PAT passed only through `PROTON_PASS_PERSONAL_ACCESS_TOKEN`. A failed read renews the session once and retries once, then refuses without echoing pass-cli's output. An empty field reads as absent (nil) on either attempt.

Check it:

```bash
clojure -X:run :command :status
```

`{:session :active}` or `{:session :renewed}` means ready. `:secret-unavailable` means the PAT entry is missing from the password store; `:session-unavailable` means the stored token is revoked or expired. In both cases ask the user to create or renew the token and store it with `pass insert -f hermes/proton-pass-pat`.

## Password-blind browser sign-in

Open the sign-in page in Hermes's managed browser first, read the live DOM for the field selector, then fill one step at a time:

```bash
clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :identifier \
  :selector '"#username"' :page-origin '"https://account.proton.me"' :purpose '"<why the sign-in is needed>"'
```

Steps are `:identifier` (username, falling back to email), `:password` and `:one-time-code` (the login's current TOTP code). `:purpose` is required (at most 200 characters). The command:

1. chooses the open tab whose origin equals `:page-origin`;
2. refuses with `:origin-mismatch` unless that page shares an exact origin with one of the item's URLs (default ports are implicit), reading the page URL from the browser's frame tree rather than from page scripts;
3. refuses with `:field-not-found` before reading any secret when the selector matches nothing;
4. reads the secret with a specific `PROTON_PASS_AGENT_REASON`;
5. refuses with `:credential-missing` when the item has no value for the step (an empty or absent value; a password made of spaces is a real value and is filled unchanged);
6. inserts the secret from a fresh isolated world (`Page.createIsolatedWorld`), which shares the DOM but not the page's JavaScript, so page scripts cannot replace the built-ins the check relies on. One function on that world's handle to the current document re-checks the origin, finds the field, confirms the field took focus (`:focus-failed` otherwise) and inserts the text in a single task. The secret enters only the isolated world, and only reaches the field after the check passes. A navigation can neither interleave nor redirect it: a replaced document destroys the world and the call fails.

Submit with a coordinate click and verify navigation yourself. A CAPTCHA or human verification is the user's to solve.

## Reading items for other tools

Library callers build credentials with `proton-pass.plugin.pass-cli/pass-cli` and call `field!`, `one-time-code!` or `login-urls!` with a reason. `field!` returns nil for an empty field (pass-cli's `Field does not exist`), so callers can fall back, for example from username to email. Every reason must be specific and at most 300 characters. For discovery without secrets, run `clojure -X:run :command :discover` (vault names) or add `:vault '"<vault>"'` (item titles and types). It uses the skill's resolved session, so it honours a `:session-dir` override, unlike bare `pass-cli` commands.

See [README.md](README.md) for configuration and fallbacks and [command.md](command.md) for exact commands.
