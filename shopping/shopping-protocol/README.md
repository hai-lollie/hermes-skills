# Shopping Protocol

A Hermes skill for sourcing and buying online safely: verified product fit,
ranked sellers, Pix and card totals, and purchases that need the user's explicit
yes to the exact order before the final click.

**Requires:** [Proton Pass](../../security/proton-pass/README.md), for card
security codes and optional sign-in.

## What it does

- Refuses buying pages that are not HTTPS, not on your site allowlist, below a
  public suffix under their allowlist entry, or whose TLS certificate is
  untrusted, expired or for another host.
- Ranks marketplace sellers by trust, weighing the rating by sales volume, and
  flags impossible reputations.
- States card (1x) and Pix totals separately, with shipping, import taxes and
  unit cost, against the user's maximum in the same currency.
- Picks the configured card and delivery address, or asks when there are
  several, and checks the address a checkout shows number by number.
- Allows the final click only for an explicit yes, given within the reply
  window counted from the question, to an order whose fields did not change.
  The card security code is filled only for that approved order.
- Checks optional monthly card caps against a private local ledger, and reads
  bank charges after an order (settled, pending, refunded, denied or possibly
  doubled).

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

Edit `config.local.edn` until `check-config` prints `:ready? true`; every other
command refuses to run until then. A fresh install must set `:site-allowlist`,
`:credit-cards`, `:delivery-addresses` and `:timezone`.

## Site allowlist

Every site you may buy from must be listed in `:site-allowlist`, and every
other site is refused. Each entry is a bare site name and matches by suffix: it
allows that site and every subdomain of it. The entry `example.com` allows
`example.com`, `www.example.com` and `pay.example.com`. It never matches
look-alikes such as `example.com.evil.invalid` or `evil-example.com`.

Because an entry allows everything below it, it must name one site, never a
shared ending. Public suffixes such as `com.br`, `com` and `co.jp`, and platform
domains such as `myshopify.com` or `github.io`, would allow every shop under
them, so `check-config` refuses them, using the bundled Mozilla Public Suffix
List. An entry can also have public suffixes below it: `amazonaws.com` is one
company's site, but `s3.af-south-1.amazonaws.com` is a public suffix whose
subdomains belong to that platform's customers. `check-site` refuses any host
where the host itself, or any name between it and your entry, is a public
suffix, and `check-config` warns you about such entries
(`:has-public-suffixes-below`) without blocking them. When two entries cover a
host, the more specific one decides. An allowlisted page still needs HTTPS on
the default port and a valid certificate for its host.

| Entry | Result |
| --- | --- |
| `ebay.com` | Allowed: `ebay.com`, `www.ebay.com` |
| `amazon.co.jp` | Allowed: `amazon.co.jp`, `www.amazon.co.jp` |
| `example.com` | Allowed: `example.com`, `pay.example.com` |
| `amazonaws.com` | Allowed: `console.amazonaws.com`. Refused: `evil-shop.s3.af-south-1.amazonaws.com` (`:public-suffix-in-between`). `check-config` warns |
| `co.jp` | Refused by `check-config` (`:public-suffix`) |
| `myshopify.com` | Refused by `check-config` (`:public-suffix`) |

The certificate check does not look up revocation: a certificate the issuer
revoked but that is otherwise valid still passes. Revocation checking is
deliberately left out.

## Running commands

Run only the documented `clojure -X:run :command ...` invocations from
[command.md](command.md). `clojure -X` lets whoever runs it call any function
on the classpath, so the commands' refusal of `:effects` and `:config`
protects you from injected arguments to those commands, not from someone who
can already run arbitrary code. Never run `clojure -X` with another function,
with `-Sdeps` or with an eval option. Every command prints exactly one EDN map;
an unexpected failure prints `{:error :internal-error :type "<exception
class>"}` without its message.

## Public Suffix List

`resources/public_suffix_list.dat` is Mozilla's
[Public Suffix List](https://publicsuffix.org/), MPL-2.0 (see the license
header at the top of the file, kept intact). It was downloaded on 2026-12-26
(list version `2026-12-23_14-22-00_UTC`) from
`https://publicsuffix.org/list/public_suffix_list.dat`. Both its ICANN and
private sections count. To refresh it, download the file again with
`curl -fsSL -o resources/public_suffix_list.dat https://publicsuffix.org/list/public_suffix_list.dat`,
update the date and version above, run the tests and open a PR that replaces
the file.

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
