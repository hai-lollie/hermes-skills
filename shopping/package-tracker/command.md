# Package Tracker command reference

This file contains exact shell invocations. It is documentation, not an auto-registered command file.

Hermes automatically exposes the installed skill as `/package-tracker`. Hermes also supports `quick_commands` for direct shell execution without an LLM, but this skill does not install global quick commands for you.

## Prerequisites

Run from the skill directory. `main!` loads `config.edn` and the locale maps before executing the command.

```bash
clojure -X:run :command :schedules
```

The default `:command` is `:scan`. `:schedules`, `:scan`, `:codes`, `:ack-code`, `:alerts`, `:record-lookup`, `:ack` and `:deliver` need `:schedule :timezone` in `config.local.edn` and are refused with `:invalid-timezone` without it.

Commands that save run one at a time. Each waits up to a minute for the one that is running, then is refused with `:tracker-busy` and changes nothing. A refusal names its `:reason`, and `:problems` lists the fields or settings to fix.

## Fetch mail

```bash
clojure -X:run :command :fetch
```

Reads every provider in `:mail :providers` through email-reader, read-only, and writes normalized JSON into `messages-dir`. It prints `:messages-written`, `:errors`, `:coverage` and `:awaiting-staging`, never mail content.

An `:mcp` provider listed in `:awaiting-staging` is read from a private file the agent staged (see email-reader's `references/mcp-staging.md`):

```bash
clojure -X:run :command :fetch :provider :assistant-mail :staged-file '"/path/to/assistant-mail.staged.json"'
```

The staged file is deleted after the run, whatever the outcome. Override the output directory with `:messages-dir '"/path"'`.

## Scan normalized mail

```bash
clojure -X:run :command :scan
```

The scan reads `messages-dir`, updates `state-file` through `tempfile`, prints pending reminders as EDN, then removes the temporary JSON messages.

Use a different entrypoint configuration when needed:

```bash
clojure -X:run :command :scan :config '"/path/to/config.edn"'
```

## Inspect the pending outbox

```bash
clojure -X:run :command :pending
```

Entries remain pending until a successful delivery plugin write is acknowledged.

## Print delivery codes

```bash
clojure -X:run :command :codes
clojure -X:run :command :ack-code :shipment-id '"order:example market:1001/A"' :code-id '"1a2b3c4d"'
```

`:codes` prints the codes the courier will ask for that the user has not heard on this occasion, each with its `:shipment-id`, `:what`, `:occasion`, `:code-id` and `:quiet?`. Nothing is written until `:ack-code`, which also settles that parcel's out-for-delivery alert on a `:delivery-day` occasion, and is refused with `:code-changed` when another code, text or day is due by now. `:scan` prints only how many are due. See [references/delivery-codes.md](references/delivery-codes.md).

## Print out-for-delivery alerts

```bash
clojure -X:run :command :alerts
```

Prints the unsent out-for-delivery alerts whose evidence is less than a day old, each with its `:shipment-id`, `:what` and the local `:when` to send it. A parcel whose delivery code is due on its delivery day is left out, because the code's message tells both. Nothing is written until `:ack`.

## Confirm out for delivery without a page

```bash
clojure -X:run :command :confirm-out-for-delivery :shipment-id '"tracking:AB123456789CD"'
```

For a carrier's message or call that the user passes on. A page is recorded with `:record-lookup` instead, which keeps its date. Prints how many alerts wait. A package that was already alerted, or is delivered or returning, gains no alert. Mail sent before this moment cannot undo the status, except a delivery or return the tracker had not seen yet. Newer mail replaces it.

## Confirm a user-reported delivery

Match the exact durable shipment ID first. Use its tracking-code key when one exists, otherwise its exact merchant-and-order key. The confirmation survives later scans of older shipping mail and removes any obsolete pending reminder without creating a duplicate delivery card.

```bash
clojure -X:run :command :confirm-delivery \
  :shipment-id '"order:amazon.com.br:701-0000000-0000001"'
```

## Add an order from its page

```bash
clojure -X:run :command :add-order :merchant '"Example Market"' :order '"1001"' :parcel '"A"' \
  :product '"Notebook"' :status :order-confirmed :eta '"2027-01-08"' \
  :page '"https://market.example/orders/1001?parcel=A"'
```

For shops listed in `:no-mail-merchants` only. Prints `{:shipment-id "order:example market:1001/A" :added? true}`, or `:added? false` when that parcel is already tracked, which changes nothing.

- `:order` and `:parcel` are quoted text. Give the parcel's own ID even when the order has only one, so its key stays the same when a second one appears.
- `:status` is `:order-confirmed`, `:label-created`, `:shipped`, `:in-transit` or `:delayed`. Add a parcel already out for delivery as `:in-transit`, then record its page with `:record-lookup`, so the user gets its alert.
- `:eta` is optional. `:page` is the parcel's own https page, opened by every sweep. An optional `:note` of one line says how to read it.

## List the shipments to check

```bash
clojure -X:run :command :open-shipments
```

Prints `{:no-mail-merchants [...] :shipments [...]}`. It writes nothing.

## Record a page lookup

```bash
clojure -X:run :command :record-lookup :shipment-id '"tracking:AB123456789CD"' \
  :result :found :status :in-transit :eta '"2027-01-08"' :page '"https://carrier.example/track?code=AB123456789CD"'
clojure -X:run :command :record-lookup :shipment-id '"tracking:AB123456789CD"' :result :failed :reason :blocked
```

A found lookup replaces the stored status, date and, with `:product`, the product name. `:delivery-code` keeps the code the page shows for the courier, 3 to 20 letters or digits as quoted text. News joins the outbox. The answer holds what to do: `:send` with the text, date and `:news-id` of the waiting reminder, `:next :codes` for a delivery code to send, `:next :alerts` for a parcel out for delivery, or `:waiting? true` when a failed check leaves a reminder unvalidated. See [references/carrier-lookups.md](references/carrier-lookups.md).

## Remove a shipment

```bash
clojure -X:run :command :remove-shipment :shipment-id '"tracking:AB123456789CD"'
```

Drops the shipment, its reminder and its lookups. It does not touch mail or the order itself.

## Deliver pending reminders

```bash
clojure -X:run :command :deliver
```

`main!` injects `ConduitPulsePlugin` when a `:pulse-add!` effect is supplied. Without it, the default is `SchedulerChatPlugin`, which prints ordinary chat reminders. A prebuilt custom implementation may be supplied as `:delivery-plugin`.

For the fallback cron procedure, read `references/scheduler-chat.md`. For Conduit response fields, read `references/pulse.md` only when the plugin is present.

## Acknowledge a delivered reminder

```bash
clojure -X:run :command :ack :shipment-id '"tracking:AB123456789CD"' :news-id '"1a2b3c4d"' :pulse-id '"123"'
```

Marks an outbox entry as told. `:scan`, `:pending`, `:alerts` and `:record-lookup` print the `:news-id` beside each text. It is refused with `:news-changed` when the entry holds other news by now, so a late acknowledgement never hides an unsent update. `:deliver` acknowledges by itself. For Conduit Pulse response fields, read `references/pulse.md` only when the Conduit plugin is present.

## Development commands

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  for source in $(find src -name '*.clj'); do
    clojure -M:mutate "$source" --test-command "bash $H" \
      --test-roots test/unit,test/integration --no-coverage --max-workers 4 || break
  done
}
```

Mutation runs go through the repository's development script `scripts/mutation-suite.sh`, which gives each clj-mutate worker the skill's files and an absolute path to `email-reader` before running `clojure -M:test`. Run `bash "$H" --check` first and trust a score only when it passes.

## Optional Hermes quick command

To expose a direct scan without an LLM, add a personal entry to `~/.hermes/config.yaml`:

```yaml
quick_commands:
  package-scan:
    type: exec
    command: cd /path/to/package-tracker && clojure -X:run :command :scan
```

Then use `/package-scan`. Replace the path with your installation directory. Do not check this personal entry into the skill repository.
