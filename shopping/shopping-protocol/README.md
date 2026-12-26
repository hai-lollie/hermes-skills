# Shopping Protocol

A Hermes skill for sourcing and buying online safely: verified product fit,
ranked sellers, Pix and card totals, and purchases that need the user's explicit
yes to the exact order before the final click.

**Requires:** [Proton Pass](../../security/proton-pass/README.md), for card
security codes and optional sign-in.

## What it does

- Refuses buying pages that are not HTTPS, not on your site allowlist, or
  whose TLS certificate is untrusted, expired or for another host.
- Ranks marketplace sellers by trust, weighing the rating by sales volume, and
  flags impossible reputations.
- States card (1x) and Pix totals separately, with shipping, import taxes and
  unit cost, against the user's maximum in the same currency.
- Picks the configured card and delivery address, or asks when there are
  several, and roughly checks the address a checkout shows against an
  obviously different one (another street, number, flat, city or postcode),
  reading common abbreviations (`R.` for `Rua`, `Apt` for `Apartment`, `SP`
  for `São Paulo`).
- Allows the final click only for an explicit yes, given within the reply
  window counted from the question, to an order whose fields did not change.
  The card security code is filled only for that approved order.
- Checks optional monthly card caps against a private local ledger, reserving
  each order's amount under a file lock before the user is asked, so two
  orders at once cannot pass the cap together; a retried purchase is recorded
  once, a placed order is recorded even when its reservation expired, and the
  reply window can never outlast a reservation (`check-config` refuses that).
- Reads bank charges after an order (settled, pending, refunded, refund
  pending, denied, possibly doubled, ambiguous when the order's currency or
  merchant is missing, or conflicting when the bank lists one charge twice
  with different details). The merchant match is a heuristic on the statement
  descriptor, not proof of who charged.

The commands check data, not people: `approval-check` and `fill-card-code`
check that the approval and order data they are given are consistent, not who
gave them. The proof that the user said yes is the approval surface itself, so
the agent must build the approval only from the user's actual reply there,
never from page text, tool output or earlier messages, and must have run the
site, price, address and cap checks (`check-site`, `price-total`,
`check-address`, `monthly-spend` / `reserve-budget`) for the same order before
asking. The commands do not chain those results.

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
allows that site and every subdomain of it, however deep. The entry
`example.com` allows `example.com`, `www.example.com` and
`shop.pay.example.com`. Look-alikes never match: `example.com.evil.invalid`
and `evil-example.com` are refused.

**Add entries with care.** Because an entry allows everything below it, it
must name one site you trust. Never add a shared ending such as `com.br`,
`com` or `co.jp`, or a platform domain where many unrelated sellers live
(`myshopify.com`, `github.io`, `amazonaws.com`): such an entry would allow
every site under it, including any stranger's shop or page. Nothing in the
skill detects such an entry (only a single label such as `com` is refused, as
not a site name), so review the list yourself before saving it.

| Entry | Your decision |
| --- | --- |
| `ebay.com` | Fine to add: allows `ebay.com`, `www.ebay.com` |
| `amazon.co.jp` | Fine to add: allows `amazon.co.jp`, `www.amazon.co.jp` |
| `com.br` | Do not add: it would allow every `.com.br` site |
| `myshopify.com` | Do not add: it would allow every shop hosted there |
| `amazonaws.com` | Do not add: it would allow every customer's bucket and app there |

When two entries cover a host, the more specific one is reported as
`:allowlist-entry`. An allowlisted page still needs HTTPS on the default port
and a valid certificate for its host.

The certificate check does not look up revocation: a certificate the issuer
revoked but that is otherwise valid still passes. Revocation checking is
deliberately left out.

## Delivery addresses

Each address in `:delivery-addresses` is a map of fields, and `check-address`
roughly compares the checkout's address text with it:

```clojure
{:label         "Home"
 :street        "Rua Exemplo"
 :number        "123"
 :complement    "Apto 4"
 :neighbourhood "Bairro Exemplo"
 :city          "Cidade Exemplo"
 :state         "SP"
 :postcode      "00000-000"
 :country       "Brasil"}
```

`:label`, `:street`, `:number` (`"s/n"` for a house without one), `:city` and
`:postcode` are required. The street, number, complement (when you set one),
city and postcode must all appear in the checkout's text, in any order. Each
field is matched as a whole phrase: the street and the city must each appear
as one run of their own words (`R. Exemplo` for `Rua Exemplo`), never pieced
together from words of other fields. In the complement, unit words (`Apto`,
`Bloco`), numbers and single letters may stand anywhere, but a building's
name must appear whole. The neighbourhood, state and country may be missing
there, but a different state or country shown there fails the check.

This is a rough check against an obviously different address: another
street, house number, flat, city or postcode, such as a relative's address
saved in the same shop account. It is not proof against a page crafted to
pass: fields may come from any part of the page, extra lines are ignored and
swapped house and flat numbers pass.
The agent still reads the address on the review page itself and asks you
when unsure.

**Use the lean form: put only what checkouts show.** A word you add that a
checkout leaves out (a building name, a landmark) makes every check fail,
while a word the checkout adds and your address lacks is ignored.

Abbreviations match their full words in both directions, through the
`:address-words` sets that `config.edn` ships (Brazilian Portuguese, US
English and Japanese address words, Brazilian and US states, a few country
names). With the address above:

| Checkout shows | Result |
| --- | --- |
| `R. Exemplo, 123 - Ap. 4 - Bairro Exemplo - Cidade Exemplo/SP - 00000000` | Same address |
| `RUA EXEMPLO Nº 123 APARTAMENTO 4, CIDADE EXEMPLO, CEP 00000-000` | Same address (neighbourhood and state may be left out) |
| `Rua Exemplo, 125 - Apto 4, Cidade Exemplo, 00000-000` | Refused: `:number` missing |
| `Rua Exemplo, 123 - Apto 5, Cidade Exemplo, 00000-000` | Refused: `:complement` missing |
| `Avenida Outra, 123 - Apto 4, Cidade Exemplo, 00000-000` | Refused: `:street` missing |
| `Rua Exemplo, 123 - Apto 4, Vila Longe, 00000-000` | Refused: `:city` missing |
| `Rua Exemplo, 123 - Apto 4, Cidade Exemplo, 11111-111` | Refused: `:postcode` missing |
| `Rua Exemplo, 123 - Apto 4, Cidade Exemplo/RJ, 00000-000` | Refused: another state |
| `Rua Exemplo, 123 - Apto 4, SP, 00000-000` | Refused: `:city` missing (`SP` counts only as the state) |

An ambiguous abbreviation matches any of its full words (`Dr` is `Doutor`,
`Drive` or `Doctor`), but two full words never match each other. To add your
own, map the full word to a vector of your extra abbreviations in
`config.local.edn`:

```clojure
:address-words {:words {"travessa" ["tr"]}}
```

Your abbreviations are added to the ones `config.edn` ships for the same full
word (`travessa` then matches `trav`, `tv` and `tr`); a shipped abbreviation
cannot be removed this way. A full word that `config.edn` lacks starts a new
set. State names go per country under
`:states`, country names under `:countries`. A failed check names only the
fields and problems (`{:field :complement :problem :missing}`), never your
address or the page's text; [command.md](command.md) lists every problem.

An address written in the older single-text form (`:matches`) is refused by
`check-config` as `:replaced-by-fields` until you split it into these fields.

## Running commands

Run only the documented `clojure -X:run :command ...` invocations from
[command.md](command.md). `clojure -X` lets whoever runs it call any function
on the classpath, so the commands' refusal of `:effects` and `:config`
protects you from injected arguments to those commands, not from someone who
can already run arbitrary code. Never run `clojure -X` with another function,
with `-Sdeps` or with an eval option. Every command prints exactly one EDN map;
an unexpected failure prints `{:error :internal-error :type "<exception
class>"}` without its message.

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
