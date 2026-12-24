# Email Reader for Hermes Agent

A shared mail reader for Hermes skills. Reading is read-only; the one opt-in write marks a message as read. Skills name a configured provider and receive provider-neutral messages with every coverage gap reported, so search, paging, reading and privacy rules live in one place.

## What it does

- Searches one mailbox page by page, within envelope and page caps, and resumes a capped search exactly where it stopped
- Reads each message without changing its flags, and checks the read belongs to its envelope
- Returns one canonical message shape for every provider (identities, thread fields, addresses, headers, bodies, parts)
- Reads attachment bytes through himalaya
- Reports caps, repeated page tokens, failed searches and unreadable messages as gaps instead of silently dropping them
- Writes collections only to owner-only files

## Providers

Providers are configuration, injected as implementations of one protocol:

- `:himalaya`: the [himalaya](https://github.com/pimalaya/himalaya) CLI (Proton Mail Bridge, Gmail and any other account himalaya supports)
- `:mcp`: output an agent staged from MCP mail tools
- `:command`: any mail CLI, through argv templates

Library callers can add their own types with `{:provider-types {:my-type constructor}}` in the settings.

## Requirements

- Hermes Agent and the Clojure CLI
- himalaya 3 on `PATH`, with the accounts you want to read, for `:himalaya` providers
- Linux with `/usr/bin/setsid` and `/usr/bin/kill`, so a timed-out command's whole process group can be stopped (without them, only the command's process tree is stopped)

## Install

Clone the repository and link this skill under the same path in your Hermes skills directory:

```bash
mkdir -p ~/.hermes/skills/email
ln -s "$PWD/email/email-reader" ~/.hermes/skills/email/email-reader
```

Skills that move onto it declare it under **Requires** and depend on it through `deps.edn` (`:local/root "../../email/email-reader"`). Install it next to any skill that requires it.

## Configure

`config.edn` has no providers. Add yours in `config.local.edn`, which git ignores and the skill deep-merges:

```bash
cp config.local.example.edn config.local.edn
```

```clojure
{:providers {:proton {:type :himalaya :account "proton" :mailbox "All Mail"}
             :gmail {:type :himalaya :account "gmail" :mailbox "[Gmail]/All Mail"}}}
```

`:staging-dir` (default `${HERMES_HOME}/email-reader/staging`) holds private collection files.

`:retry` reruns a `:himalaya` or `:command` call whose command exits unsuccessfully, for example when Proton Bridge closes the IMAP connection during a long run of reads. The default `{:attempts 4 :base-delay-ms 2000 :max-delay-ms 30000}` waits 2 s, 4 s and 8 s between attempts, doubling each time up to the cap. Payload refusals and timeouts are not retried. A call still failing after the last attempt becomes a gap as before. `{:retry {:attempts 1}}` turns retries off.

## Usage

```bash
clojure -X:run :provider :proton :query-terms '["subject:invoice" "date:30d"]' :max-envelopes 100
```

See [command.md](command.md) for every option, and [SKILL.md](SKILL.md) for the library API and the canonical message.

## Development

```bash
clojure -M:test
clj-kondo --lint src test
```

Integration flows run a stand-in himalaya script and delete their temporary directories.
