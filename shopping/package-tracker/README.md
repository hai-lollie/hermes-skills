# Package Tracker for Hermes Agent 🌸

Read shipping email, extract delivery evidence with Clojure, and route only new or changed package updates through an available delivery adapter. Conduit Pulse is optional. No duplicate four-times-daily cards for the same shipment. ✨

## What is Hermes?

[Hermes Agent](https://hermes-agent.nousresearch.com/docs/) is an open-source AI agent framework from Nous Research. It runs in a terminal, desktop app and messaging platforms, with reusable skills, persistent state, MCP connectors and scheduled jobs.

This repository is a **Hermes skill**: a reusable operating procedure plus a Clojure implementation. Once installed, Hermes exposes it as `/package-tracker`.

## What the skill does

- Searches Gmail, Proton Mail or any other mailbox read-only through the [Email Reader](../../email/email-reader/README.md) skill
- Injects English and Portuguese rules from EDN files, and recognises "out for delivery" in Japanese, Spanish, French, German and Italian too
- Extracts merchant, product name, order, carrier, tracking code, precise delivery status and estimated delivery
- Deduplicates shipments across providers and repeated runs
- Alerts once per package, right away, when it is out for delivery
- Finds the code a courier asks for at the door (Amazon Brazil, Mercado Livre) and sends it to the Inbox and the phone
- Follows orders from shops that send no shipping mail, added from their order page
- Sends what tracking pages show through the same outbox as mail, so the same news is never told twice
- Keeps a persistent outbox until the configured delivery adapter confirms each reminder
- Runs on fixed daily schedules without noisy unchanged reports

The commands do **not** mark mail as read, change folders, contact carrier websites, infer missing fields or place orders. Hermes opens the tracking pages itself and hands what they show to the commands.

## Requirements

- Hermes Agent
- Clojure CLI
- The [Email Reader](../../email/email-reader/README.md) skill, installed at `email/email-reader` beside this skill's `shopping/` directory, with at least one configured mail provider
- Babashka for the integration fixture commands
- Optional: the Conduit plugin with Pulse enabled for Pulse cards

## Install

Clone the repository and link this skill **and Email Reader** into the active Hermes skills directory, keeping their relative paths (this skill reads mail through `:local/root "../../email/email-reader"`):

```bash
git clone <repository-url> hermes-skills
cd hermes-skills
mkdir -p ~/.hermes/skills/shopping ~/.hermes/skills/email
ln -s "$PWD/email/email-reader" ~/.hermes/skills/email/email-reader
ln -s "$PWD/shopping/package-tracker" ~/.hermes/skills/shopping/package-tracker
cd ~/.hermes/skills/shopping/package-tracker
clojure -M:test
```

If `clojure` reports `Local lib email-reader/email-reader not found`, Email Reader is missing from that path.

Ask Hermes to reload skills, then run:

```text
/package-tracker
```

For other Hermes profiles, install under that profile's `$HERMES_HOME` instead of the default `~/.hermes`.

## Configure

### Mail providers

Mail providers are configured once, in Email Reader (see its README). This skill names the ones to read in the `:mail` section of `config.edn`. The public default reads none; choose yours in the gitignored `config.local.edn`:

```bash
cp config.local.example.edn config.local.edn
```

```clojure
{:mail {:providers [:gmail :proton]}}
```

`:mail` also holds the search: `:lookback-days` (45), `:max-envelopes` per provider and sweep (100) and the shipping `:query-terms`. Write each term as one plain ASCII word, or as `subject:word` or `body:word` when the bare word is too common: some servers (Proton Mail through Bridge, for one) miss phrases and words with accents or Japanese characters without reporting it. The shipped Japanese terms therefore find nothing there, and Japanese mail is listed only when it also holds one of the other words. A list in `config.local.edn` replaces the shipped one. Never add keys or passwords to this repository.

### Shops that send no mail

Some marketplaces, Mercado Livre for example, can send no shipping mail. List yours in `config.local.edn`:

```clojure
{:no-mail-merchants ["Mercado Livre"]}
```

Each sweep then reads their order pages in the signed-in browser and adds new parcels with `:add-order`. Their parcels stay open until they arrive, whatever their age. The name must match in full, except for upper and lower case:

| With `["Example Market"]` | |
|---|---|
| `Example Market`, `EXAMPLE MARKET` | accepted |
| `Example`, `Example Market BR` | refused |

### Schedule and runtime paths

Set `{:schedule {:timezone "Area/City"}}` in `config.local.edn`, with your zone's IANA name. There is no default: without it, `:schedules`, `:scan`, `:codes`, `:ack-code`, `:alerts`, `:record-lookup`, `:ack` and `:deliver` are refused, because they depend on your local day.

**Upgrading:** earlier versions shipped a timezone, so set yours before the next sweep.

`config.edn` also defines fixed local times, locale files, the temporary mail directory, durable state and the tempfile used for atomic writes:

```clojure
{:schedule {:timezone nil ; required, set yours in config.local.edn
            :times ["03:00" "10:00" "15:00" "21:00"]}
 :alerts {:lead-minutes 2
          :quiet-hours {:from "22:00" :to "07:30"}}
 :locale-files ["src/package_tracker/en_us.edn"
                "src/package_tracker/pt_br.edn"
                "..."]
 :messages-dir "${HERMES_HOME}/package-tracker/messages"
 :state-file "${HERMES_HOME}/package-tracker/tracking.edn"
 :tempfile "${HERMES_HOME}/package-tracker/tracking.edn.tmp"
 :lookup-log "${HERMES_HOME}/package-tracker/lookups.json"}
```

Each time becomes an independent Hermes cron entry. Ask Hermes to install the schedules using `SKILL.md`, or manage them with its cron tools.

### Notification plugins

Delivery uses Clojure `defprotocol` and `defrecord` behind `DeliveryPlugin`:

- **ConduitPulsePlugin (`hermes-conduit`)** requires the `hermes-conduit` plugin and an injected `conduit_pulse_add` effect. It creates Pulse cards when available.
- **SchedulerChatPlugin (`default-scheduler`)** is the default when Conduit is absent or Pulse is off. Pending updates appear in the scheduled job's response, which goes to the Inbox by default, with no Conduit dependency.

`main!` selects Conduit only when its Pulse effect is injected, otherwise it injects the scheduler implementation. A custom plugin can be supplied with `:delivery-plugin`.

Pulse text names the product when the mail identifies one and distinguishes damaged returns, returns to sender, recipient-unavailable attempts and delays. Long product names are shortened before they can hide the exception or tracking code, and returned parcels do not retain stale delivery estimates.

For Conduit response fields, read `references/pulse.md`. For the fallback, read `references/scheduler-chat.md`. For the once-per-package out-for-delivery alert, read `references/out-for-delivery.md`. For the codes a courier asks for, which go to the Inbox and never to Pulse, read `references/delivery-codes.md`.

## Use the Clojure commands

The entrypoint is `package-tracker.plugin.cli/main!`. Clojure CLI passes it an EDN map:

```bash
clojure -X:run :command :schedules
clojure -X:run :command :fetch
clojure -X:run :command :scan
clojure -X:run :command :codes
clojure -X:run :command :alerts
clojure -X:run :command :pending
clojure -X:run :command :deliver
clojure -X:run :command :open-shipments
```

Commands that save take turns through a lock, so two sweeps never overwrite each other.

See [command.md](command.md) for adding orders, recording page checks, configuration overrides, outbox acknowledgement, development commands and an optional Hermes quick command.

## Why `logic/` and `plugin/`?

The directory names make side effects visible:

- `logic/` contains pure schedule, normalization, extraction and outbox functions.
- `plugin/` contains adapters that read files, read mail through Email Reader or print output.
- A function calling a `!` function also ends in `!`.

Here, `plugin/` means **Clojure side-effect adapters inside this skill**, not a Hermes desktop UI plugin. The utility is a strict boundary: domain behavior stays deterministic and easy to test, while integrations remain replaceable. 💙

## Real-mail fixtures with privacy

The Proton fixture set holds fourteen shipping mails with the shape of real ones. Shops, products, dates and codes are invented; only carriers, parcel services and Amazon keep their names, because the parser recognises them or their wording.

Fixtures preserve useful mail shapes while replacing message IDs, order numbers, tracking codes, products and recipient details with synthetic values. Runtime mail and tracking state stay outside the repository. See `references/fixtures.md` for the collection procedure.

## Develop and contribute

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
```

Unit tests live in `test/unit`. Integration tests cover command execution, filesystem state, architecture rules and sanitized real-mail fixtures. Mutation testing uses `clj-mutate`; see [command.md](command.md) for the complete loop.

Please preserve the read-only mail guarantee, privacy boundaries, short docstrings and `logic/` versus `plugin/` separation. Small, tested provider or locale additions are especially welcome. 🎀
