# Proton Pass for Hermes Agent

A Hermes skill that reads credentials from Proton Pass through `pass-cli` and an AI agent token, keeps the agent session alive, and fills browser sign-in forms without secrets entering the agent transcript. Other skills inject it as their credential dependency.

## What it does

- Keeps an isolated pass-cli session and renews it from a token stored in the local password store
- Requires a specific audit reason, at most 300 characters, for every item read
- Reads one field, the login's current one-time code, or only a login's website URLs
- Inserts an identifier, password or one-time code into an open browser page through Chrome DevTools, checking the URL origin and the document's real origin on the very document that receives it
- Lets a login item also match its site with or without a leading `www.` label when you switch that on; this is off by default (see [The www variant](#the-www-variant))
- Inserts a saved card's security code into a checkout's card field frame, only for the card ending in the digits the caller names
- Fills on a remote browser, such as a cloud browser session, when you list its host; this is off by default (see [Remote browsers](#remote-browsers))
- Lists vault names or one vault's item titles and types (`discover`) inside its own session
- Prints outcomes only, never secret values

It does **not** create, edit or delete Proton Pass items.

## Requirements

- Hermes Agent
- Clojure CLI
- [Proton Pass CLI](https://protonpass.github.io/pass-cli/get-started/installation/) 2.8 or later on `PATH`
- A Proton Pass plan with AI access tokens, and an agent token with viewer access to the needed vaults or items
- [`pass`](https://www.passwordstore.org/) holding the token at `hermes/proton-pass-pat`
- Chromium for browser fills and the browser test suite
- Linux with `setsid` (util-linux) and `pgrep` (procps): every `pass-cli` call runs in its own session so the whole process group can be stopped and confirmed gone. macOS and Windows are not supported.

## Install

Install the process tools first (most distributions ship them already):

```bash
# Fedora, RHEL
sudo dnf install util-linux-core procps-ng
# Debian, Ubuntu
sudo apt install util-linux procps
# Check
command -v setsid pgrep
```

```bash
cd ~/.hermes/skills/security/proton-pass
pass insert -f hermes/proton-pass-pat
clojure -X:run :command :status
```

## Limit what the token can reach

The skill reads whatever vault and item a call names; it does not restrict vaults itself. What the agent can reach is decided by the access token you create in Proton Pass, so keep it small:

- Put only the logins the agent needs in a dedicated vault (for example `Agent Vault`), and create the token for that vault alone. A token granted every vault lets any caller of the skill read every login.
- Set an expiration on the token and rotate it; you can revoke it at any time in Proton Pass.
- Tokens are read-only: the agent cannot create or edit items.
- Every read is logged in Proton Pass with the reason the skill sends (`:purpose`), so review that log now and then.
- Check what the token can see with `clojure -X:run :command :discover`, which lists vault names only.

See Proton's [access tokens announcement](https://proton.me/blog/pass-access-tokens) for how tokens, vault sharing and audit logs work.

## Configure

`config.edn`:

```clojure
{:command "pass-cli"
 :session-dir "${HERMES_HOME}/pass-cli-session"
 :pat-entry "hermes/proton-pass-pat"
 :timeout-ms 30000
 :reason-max-length 300
 :remote-browser {:hosts []}
 :origin-rules {:www-variant false}}
```

`config.local.edn` is ignored by git and deep-merged over these values; `config.local.example.edn` shows the remote-browser and origin-rule settings. Add `:devtools-endpoint "http://127.0.0.1:PORT"` to target a specific browser; it is used as given, without the check below. Otherwise the newest Hermes-managed Chromium that is still running is used, found through the `DevToolsActivePort` files of the throwaway profiles in `cache/browser/chromium`, the persistent ones in `browser-data` and the copy of your own browser profile in `browser-profile`, which Hermes makes when you let it use your real profile. With that copy, credentials are typed into a browser that also holds your copied logins. A browser counts only when a program of your own user listens on 127.0.0.1 at the file's port (read from `/proc/net/tcp` and `/proc/net/tcp6`) and answers within two seconds with the browser ID the file holds. A file left by a crashed browser is therefore skipped, even when another program has taken its port since; so is a browser too busy to answer in time. Only pages and frames whose DevTools address is on that same port are used, and the same check runs again once connected to the page, before any command is sent to it. Programs running as your own user are trusted.

## The www variant

By default, a sign-in fill types a secret only when the page's origin (scheme, host and port) equals the origin of one of the login item's website URLs. Many items are saved for `https://example.com` while the site's sign-in form is on `https://www.example.com`, or the reverse, and that fill is refused with `:origin-mismatch`. To let both hosts of a site match, switch the rule on in `config.local.edn`:

```clojure
{:origin-rules {:www-variant true}}
```

It is off in the public configuration. `false` or an absent `:www-variant` keeps the exact check. Any other value (`"true"`, `1`, `nil`), or an `:origin-rules` that is not a map, is refused rather than read as on or as off: `fill` stops with `:invalid-setting`, naming `:origin-rules`, before it reads anything from Proton Pass or touches the browser. `status`, `discover` and `fill-card-code` never read the setting and keep working. A misspelt key inside the map is not detected; it leaves the rule off. The rule is read from the configuration the command loads. `fill` has no argument for it, on purpose, and ignores an `:origin-rules` argument: the switch loosens a security check, so it cannot be turned on for one call.

With it on, each eligible item URL allows one more origin, its www variant: its host without the leading `www.` label when it has one, otherwise its host with `www.` in front. Scheme and port stay the same. A host that already starts with `www.` only has that label removed; it never gains a second one. The page URL's origin, the document's real origin and the check that runs inside the document all use that same list of origins.

An item URL is eligible when all of these hold:

- its scheme is `https`;
- its host is a name of two or more labels written in ASCII, punycode included (`xn--caf-dma.example`): not an IP address, not a single-label host such as `localhost`, and not a name spelled in Unicode (`café.example`);
- the host has no trailing dot and is at most 253 characters long, the longest DNS name, and so is its variant;
- the port is the scheme's default or between 1 and 65535;
- when the host starts with `www.`, what is left without it still has two or more labels (`www.com` is not eligible).

| Item URL | Page | Result with `:www-variant true` |
| --- | --- | --- |
| `https://example.com/login` | `https://www.example.com/account` | accepted: `www.` added |
| `https://www.example.com` | `https://example.com/login` | accepted: `www.` removed |
| `https://shop.example:8443` | `https://www.shop.example:8443` | accepted: same port |
| `https://example.com` | `https://login.example.com`, `https://m.example.com`, `https://www2.example.com`, `https://wwwexample.com` | refused: any other host is another origin |
| `https://www.example.com` | `https://www.www.example.com` | refused: a host that starts with `www.` only has it removed |
| `https://example.com` | `https://www.example.com:8443` | refused: another port |
| `https://example.com` | `http://www.example.com` | refused: another scheme |
| `http://example.com` | `http://www.example.com` | refused: an `http` item URL gets no variant |
| `https://192.0.2.7`, `https://[2001:db8::1]`, `https://localhost`, `https://intranet` | any other host | refused: IP addresses and single-label hosts get no variant |
| `https://www.com` | `https://com` | refused: removing `www.` must leave a name of at least two labels |
| `https://xn--caf-dma.example` | `https://www.xn--caf-dma.example` | accepted: a punycode host is written in ASCII |
| `https://café.example` | `https://www.xn--caf-dma.example` | refused: a host spelled in Unicode gets no variant |
| `https://example.com:65536` | `https://www.example.com:65536` | refused: no browser can be on a port above 65535, so the item URL gets no variant |
| an `https` host longer than 253 characters, or one whose variant would be | any other host | refused: no DNS name is that long |

A host written with a trailing dot (`https://example.com./`) and an item URL on port 0 get no variant either. The skill does not convert a Unicode host to punycode: it reads no origin from such an item URL, so that URL matches no page at all, with the rule on or off. Save the punycode spelling, which is the one the browser reports. The rule compares names only: no DNS lookup, no public-suffix list, no network.

What the setting loosens: with it on, a secret saved for one of the two hosts can be typed on the other. The skill compares the two names and nothing else; it does not check that both hosts belong to the same owner. That holds for an ordinary site and its `www.` host, and the rule is unsafe wherever it does not hold: a `www.` host that someone else has taken over (for example through a DNS record left pointing at a service the owner no longer uses), or a `www.` name that is one customer's site under a domain shared by many customers. The rule applies to every login item at once, not to chosen items. Leave it off if you would rather add the second URL to the few items that need it, after confirming that origin as [SKILL.md](SKILL.md) describes.

The card security code fill does not use the rule: its origins come from the command and are matched exactly. From Clojure, `browser-fill/fill-sign-in!` takes the rule in its request as `:origin-rules {:www-variant true}`; without that key the check is exact, and a malformed value is refused with `:invalid-setting` before the item is read.

## Remote browsers

By default every fill goes to a browser on this machine. A fill can instead go to a remote browser, such as a cloud browser session, that offers one DevTools WebSocket address for the whole browser. This way of reaching one is off until you list the browser's host in `config.local.edn`:

```clojure
{:remote-browser {:hosts ["browsers.example"]}}
```

How an address is matched against `:hosts`:

| `:hosts` | Address in the file | Result |
| --- | --- | --- |
| `["browsers.example"]` | `wss://browsers.example/cdp?token=...` | accepted |
| `["browsers.example"]` | `wss://Browsers.Example:8443/cdp` | accepted: letter case and port do not matter |
| `["browsers.example"]` | `wss://eu.browsers.example/cdp` | refused: a subdomain is another host |
| `["browsers.example"]` | `ws://browsers.example/cdp`, `https://browsers.example/cdp` | refused: only `wss://` addresses are used |
| `[]` or absent | any | refused: no remote browser is allowed |

`:hosts` governs only the address-file way described here. `:devtools-endpoint` is still used as given and is not checked against it, so an endpoint you set there to a machine other than this one stays in use: remove it from `config.local.edn` if these hosts should be the only remote browsers.

Put the session's address in a file only you can reach, and name that file in the command. The address usually carries the session's access token, so it never goes into a command argument:

```bash
dir="${HERMES_HOME:-$HOME/.hermes}/local/proton-pass"
mkdir -p "$dir" && chmod 700 "$dir"
rm -f "$dir/remote-browser"
(umask 077 && set -o noclobber && <command that prints the wss:// address> > "$dir/remote-browser")
clojure -X:run :command :fill :vault '"<vault>"' :item '"<login item>"' :step :password \
  :selector '"#password"' :page-origin '"https://account.example"' :purpose '"<why the sign-in is needed>"' \
  :remote-browser "\"$dir/remote-browser\""
```

`rm -f` and `noclobber` make the shell create a new file every time: writing over an older file would keep that file's permissions, and would follow a link left in its place. If the address was ever written somewhere others could read it, end that browser session; tightening the permissions afterwards does not take the token back.

`fill-card-code` takes the same `:remote-browser` argument. A command that carries `:remote-browser` uses only that browser: it never falls back to the local one or to `:devtools-endpoint`, not even when the value is empty, `nil` or not a path, which is a refusal.

What the skill checks:

- The address file is a regular file (not a link) that you own and that group and others cannot access, in a directory that you own and that group and others cannot write, or the fill is refused with `:remote-browser-file-not-private`. Whoever can read the file can control that browser, and whoever can replace it chooses where secrets are typed. Only the file and the directory holding it are checked, not the directories above, and the file is opened without following a link.
- The file holds at most 4096 bytes; a larger one is refused with `:invalid-remote-browser` without being read further.
- The address is a `wss://` address on a listed host, checked before any connection is made and before the vault is read.
- The page and frame checks are the same as on a local browser: the tab's URL origin, the document's real origin, the origins above a card field, and the insertion from an isolated world.
- The address is never printed. A refusal may name its host (`:host`), never the rest of the address, where the token is.
- A command the remote browser refuses is reported as `:devtools-error` with the command's `:method` and the numeric `:code` only. The remote browser's own error text is dropped, because a provider's proxy could repeat a token or a typed value in it. A local browser's error keeps its `:message`.
- The remote browser must list its targets and name a session for the chosen one; an answer without them is a `:devtools-error` naming `Target.getTargets` or `Target.attachToTarget`, and no command is sent outside a session.

What it cannot check:

- **That the browser is yours.** A local browser is found through its own port file and your user's listening socket. A remote browser is accepted because its address is on a listed host with a valid TLS certificate, nothing more: any session on that host passes, so an address file written by someone else sends your secret to their session.
- **What the provider does.** The secret is typed on the provider's machine, in a browser the provider runs. The provider can see it, and every answer the checks rely on comes from that browser. List only the hosts of providers you would trust with the passwords and card codes you fill there.

Every command to a remote browser crosses the network, so the time between reading the secret and inserting it is longer than on a local browser. Fill only on a settled page.

## Use from another skill

```clojure
(require '[proton-pass.plugin.pass-cli :as pass-cli]
         '[proton-pass.plugin.process :as process])

(def credentials
  (pass-cli/pass-cli settings
                     {:run-command! (process/command-runner! "pass-cli" 30000)
                      :read-secret! (process/secret-reader! ["pass" "show"] 30000)}))

(pass-cli/field! credentials {:vault "<vault>" :item "<login item>" :field "password"}
                 "Authenticate the nightly backup")
```

`proton-pass.plugin.pass-cli/Credentials` is the injection contract: `field!`, `one-time-code!`, `login-urls!` and `card!` (a card item's last four digits and security code only). Tests and other password managers can supply their own record.

To fill a card's security code from Clojure, pass the credentials, a `:with-target!` effect and the request:

```clojure
(require '[proton-pass.plugin.card-fill :as card-fill]
         '[proton-pass.plugin.managed-browser :as managed-browser])

(card-fill/fill-card-code!
 credentials
 {:with-target! (fn [choose-target work] (managed-browser/with-target! hermes-home choose-target work))}
 {:vault "<vault>" :item "<card item>" :card-ending "<last four digits>"
  :page-origins ["https://shop.example"] :field-origin "https://fields.example"
  :selector "#securityCode" :purpose "<why the payment is made>"})
```

It returns `{:filled :card-code :card-ending "<last four digits>"}`. `managed-browser/with-target!` and `devtools/with-target!` open any one of the browser's own DevTools targets, frames included, that a chooser picks from the listing; `remote-browser/with-target!` (`proton-pass.plugin.remote-browser`, called with the `:remote-browser` settings map and the address file) does the same on a remote browser, over that browser's own socket; `browser-fill/fill-secret!` reads a secret only after checking the frame's URL origin and its document's real origin (`securityOrigin` in the frame tree), with `:parent-origins` the origin of every frame and page above it, and the field, and inserts it from an isolated world that repeats those origin checks in the same task.

Before the agent fills a card code for the user:

- Close other tabs on the checkout origin. The card field frame is chosen among every page the browser has open on a checkout origin, not only the tab the agent is using; two matching frames are refused with `:card-field-not-found`.
- Fill only on a settled checkout page. If the card frame navigates to another site while the vault is read, the code is sent into that site's renderer process, inside Hermes's isolated world, before the in-document check refuses it. Page scripts cannot read isolated-world arguments, so only a compromised renderer could use the code. The sign-in fill has the same window.

## Fallbacks

| Situation | Outcome | What to do |
| --- | --- | --- |
| Session expired | renewed once automatically | nothing |
| Token entry missing from the password store | `:secret-unavailable` | store the token with `pass insert -f hermes/proton-pass-pat` |
| Token revoked or expired, so the renewed session stays signed out | `:session-unavailable` | create or renew the agent token, then store it with `pass insert` |
| Read fails twice | `:credential-unavailable` | check the item title, vault and the token's access |
| Page URL or the document's real origin differs from the item's URLs (a sandboxed page has an opaque origin) | `:origin-mismatch` | open the real sign-in page; never fill elsewhere, and never add an unverified origin to the item. When the page is the www variant of an eligible item URL, as [The www variant](#the-www-variant) defines it, the user may switch that rule on; it does not help for any other pair |
| `:origin-rules` in the configuration is not a map, or its `:www-variant` is neither `true` nor `false` | `:invalid-setting` with `:setting` | write `:origin-rules {:www-variant false}`, or `true`, in `config.local.edn`; which one is the user's decision |
| Selector missing | `:field-not-found` | re-read the live DOM and retry with the right selector |
| No Hermes-managed browser of your user is running, or it was replaced while connecting | `:browser-not-found` | open the sign-in page in the managed browser, or set `:devtools-endpoint` |
| No matching tab | `:page-not-found` | open the sign-in page in the managed browser first |
| Fill without a `:purpose` | `:missing-access-reason` | describe why the sign-in is needed (at most 200 characters) |
| Login item has no value for the step | `:credential-missing` | add the username, password or authenticator to the item |
| Field cannot take focus (for example disabled) | `:focus-failed` | wait for the page to enable the field, then retry |
| Page replaced while filling | `:devtools-error` | reload the sign-in page and retry the step |
| `:field-origin` or a `:page-origin` value is not an absolute URL, or no `:page-origin` is given | `:invalid-origin` with `:field` | pass absolute origins such as `https://fields.example`; nothing was opened or read |
| No card field frame on `:field-origin` inside a page on a `:page-origin`, or more than one | `:card-field-not-found` with `:found` | wait for the payment form, check both origins on the live page, close other tabs on the checkout origin |
| The card field frame's URL or its document's real origin is not `:field-origin` (for example a sandboxed frame) | `:origin-mismatch` | stop; do not fill this checkout |
| The card field frame has no parent page, or a frame or page above it is not on a `:page-origin` value | `:parent-origin-mismatch` with `:parent-origin` | stop, reload the checkout from its real site; the code was not inserted |
| The remote browser's host is not in `:remote-browser` `:hosts`, which is empty by default | `:remote-browser-not-allowed` with `:host` | list the host in `config.local.edn` only when you trust that provider with the secrets filled there; nothing was opened or read |
| The address in the file is not a `wss://` address, or the file is larger than 4096 bytes | `:invalid-remote-browser` | write only the browser's own `wss://` DevTools address into the file |
| The address file is missing, unreadable or not valid UTF-8, or `:remote-browser` is empty, `nil` or not a path | `:remote-browser-file-unreadable` | write the address file and pass its path in quotes; the local browser was not used instead |
| The address file is a link, not a regular file, owned by another user, or accessible to group or others, or its directory is not yours or is writable by group or others | `:remote-browser-file-not-private` | delete it and create it again as shown under [Remote browsers](#remote-browsers), in a directory you own that only you can write; if others could read it, end that browser session |
| The remote browser does not open its DevTools socket within five seconds (ended session, wrong address, network) | `:browser-unreachable` with `:failure` naming the error class | start a new session and write its address; the address itself is never shown |
| `:card-ending` is not four digits in a string | `:invalid-card-ending` | quote the last four digits: `:card-ending '"1111"'` |
| Saved card does not end in `:card-ending` | `:wrong-card` | ask the user which card to use |
| Card item has no security code | `:credential-missing` | add the security code to the card item |
| Command stalls past `:timeout-ms` | `:command-timed-out` | retry later or raise `:timeout-ms` |
| A command's processes not confirmed stopped | `:cleanup-failed` with `:process-group` | retry only when `pgrep -g <process-group>` exits with status 1 (no process matched) |

When Proton Pass is unavailable, a calling skill may fall back to its own documented sign-in path, such as Hermes's `browser_vault`, and must say so.

## Develop

```bash
clojure -M:test
clj-kondo --lint src test
```

Pure request, reason and origin rules live under `logic/`; process, password-store, DevTools and CLI adapters live under `plugin/`. Unit tests are offline. Integration tests use fake pass-cli runners, real temporary scripts and captured output shapes with synthetic values. The browser suite starts throwaway headless Chromium instances with `--password-store=basic` (a locked desktop keyring otherwise stalls every network request) and checks a real sign-in form served on loopback, plus a card field frame served from another site name mapped to loopback with `--host-resolver-rules`, including one wrapped in a same-site frame of other content and one in a sandboxed frame. The www variant, an `https`-only rule, is checked in the same throwaway Chromium against sign-in pages served over TLS on loopback with a certificate that `keytool` creates for each run (the browser is started with `--ignore-certificate-errors`), under `shop.example` names mapped to loopback; that server answers on threads of its own, because each host name the browser visits leaves one of its threads busy and a single thread stalled on the third host name. The remote-browser path is exercised against the same throwaway Chromium through the browser's own DevTools socket, and its address checks against loopback listeners; no test reaches a real remote browser.
