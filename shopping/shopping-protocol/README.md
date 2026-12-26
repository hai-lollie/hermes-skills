# Shopping Protocol

A Hermes skill for sourcing and buying online safely: verified product fit,
ranked sellers, Pix and card totals, and purchases that need the user's explicit
yes to the exact order before the final click.

**Requires:** [Proton Pass](../../security/proton-pass/README.md), for card
security codes and optional sign-in.

## What it does

- Refuses buying pages that are not HTTPS, not on the user's site allowlist, or
  whose TLS certificate is untrusted, expired or for another host.
- Ranks marketplace sellers by trust, preferring sales volume over a perfect
  rating from a handful of sales.
- States card (1x) and Pix totals separately, with shipping, import taxes and
  unit cost, against the user's maximum.
- Picks the configured card and delivery address, or asks when there are several.
- Allows the final click only for an explicit, unexpired yes to an order whose
  fields did not change.
- Checks optional monthly card caps against a private local ledger, and reads
  bank charges after an order (settled, pending, denied or possibly doubled).

The judgement (research procedure, safety rules, checkout steps) is in
[SKILL.md](SKILL.md); exact commands are in [command.md](command.md).

## Install

Clone the repository and link this skill and Proton Pass into your Hermes
skills directory at the same relative paths (see the root README). Then:

```bash
cd shopping/shopping-protocol
cp config.local.example.edn config.local.edn
chmod 600 config.local.edn
clojure -X:run :command :check-config
```

Edit `config.local.edn` until `check-config` prints `:ready? true`. Every site
you may buy from must be listed in `:site-allowlist`.

## Privacy

`config.local.edn`, the ledger and the optional notes file hold personal data
and stay outside version control. Command output names addresses by label and
cards by their last four digits only, and refusals never echo the refused value.

## Development

```bash
clojure -M:test
clj-kondo --lint src test
```

Mutation testing and the other checks are in [command.md](command.md).
