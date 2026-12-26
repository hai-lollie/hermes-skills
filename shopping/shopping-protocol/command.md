# Shopping Protocol command reference

Exact shell invocations. Run from the skill directory. Every command prints one
EDN map. A refusal prints `{:error <reason> :field <key>}` and never the refused
value. Personal values live in `config.local.edn` beside `config.edn`
(git-ignored, deep-merged). The command line always reads these two files and
uses the real clock, certificate check and Proton Pass; it refuses `:config`
and `:effects` with `{:error :unsupported-option :option <key>}`. Every
command except `check-config` refuses to run while the config has problems,
printing `{:error :config-not-ready :problems [..]}`.

`clojure -X` reads arguments as EDN, so strings need EDN quotes inside shell
quotes (`:url '"https://shop.example/p/1"'`).

## Setup check

```bash
clojure -X:run :command :check-config
```

Prints `{:ready? true :problems []}`, or every missing or malformed key by its
path, for example `{:key [:credit-cards 0 :ending] :problem :not-four-digits}`.
A fresh install names `:site-allowlist`, `:credit-cards`, `:delivery-addresses`
and `:timezone`. Allowlist entries must be bare site names that are not a
public suffix themselves (`:public-suffix` for `com.br`, `co.jp`,
`myshopify.com` or `github.io`, checked against the bundled Mozilla Public
Suffix List). A `:card-fields` site off the allowlist is `:not-on-allowlist`,
and a page origin that would fail `check-site` (not HTTPS, another port, a host
off the allowlist) is `:page-origin-not-allowlisted`.

## Site check (before any sign-in or purchase step)

```bash
clojure -X:run :command :check-site :url '"https://www.shop.example/p/1"'
```

`:allowed? true` only for HTTPS on the default port, a host on
`:site-allowlist` (or its subdomain) and a valid TLS certificate for that host.
Otherwise `:reason` is `:not-https`, `:unexpected-port`, `:not-on-allowlist`,
`:malformed-url` or `:bad-certificate` (with `:certificate` naming `:untrusted`,
`:expired`, `:not-yet-valid`, `:hostname-mismatch`, `:unreachable` or
`:handshake-failed`). `:handshake-failed` can be a transient network failure:
retry once, and treat a repeat as a refusal.

## Sellers

```bash
clojure -X:run :command :rank-sellers \
  :sellers '[{:seller-name "Tiny Shop" :sales 10 :stars 5.0} {:seller-name "Busy Shop" :sales 25000 :stars 4.6}]'
```

Optional seller keys: `:site-itself? true`, `:official-store? true`. Thresholds
come from `:seller {:min-sales 100 :min-stars 4.0 :prior-sales 1000}`. The site
itself comes first, then official stores, then other sellers by a rating
weighed by sales: `(sales * stars + prior-sales * min-stars) / (sales +
prior-sales)`, so few sales pull the rating toward `:min-stars`. Flags:
`:low-volume`, `:unknown-reputation` (sales or stars missing), `:low-rating`,
and `:invalid-reputation` (stars outside 0 to 5, negative sales, or not
numbers), which always ranks last.

## Prices (Pix and card)

```bash
clojure -X:run :command :price-total \
  :offer '{:card-price 120.00M :pix-price 108.00M :quantity 2 :shipping 15.50M :import-taxes 0 :units-per-pack 10 :currency "BRL"}' \
  :max-total 300 :max-currency '"BRL"'
```

Prints the card (1x) and Pix totals and unit costs rounded to cents,
`:pix-saving`, and `:verdict` `:within-max`, `:over-max` (with `:over-by`,
rounded up to the cent) or, without `:max-total`, `:confirm-prices-with-user`.
The maximum is compared with the exact, unrounded total, so 300.004 is over a
maximum of 300. With `:max-total`, a missing `:max-currency` or offer
`:currency` is `:missing-currency`, and two different currencies are
`:currency-mismatch`; the totals are still printed. Prices, counts and
`:max-total` must be finite decimal numbers (no NaN, infinity or ratio such as
`1/3`); anything else is refused as `{:error :invalid-price :field <key>}`.

## Card, address and sign-in

```bash
clojure -X:run :command :choose-card
clojure -X:run :command :choose-card :card-ending '"0000"'
clojure -X:run :command :choose-address
clojure -X:run :command :choose-address :label '"Home"'
clojure -X:run :command :check-address :label '"Home"' :shown '"<address text the checkout shows>"'
clojure -X:run :command :sign-in-route
clojure -X:run :command :sign-in-route :unavailable '[:hermes-vault]'
```

`:status` is `:chosen`, `:ask-user` (several configured, none named) or
`:not-configured`. Addresses are named by label only; the address text is never
printed. `check-address` ignores case, accents, punctuation and line breaks,
and joins postcode digit groups (`01234-567` equals `01234567`). It prints
`:same-address? true` only when every word, single letter (`Bloco C`) and
number of the configured address appears in the shown one, every house, flat
or block number of up to four digits follows the same word as in the
configured text (`Apto 34`, so swapped numbers fail), and the shown text has no
number that the configured address lacks (an extra delivery line fails).
`:sign-in-route` treats `:proton-pass` as available when `pass-cli` is
on `PATH`; pass `:unavailable` for systems the agent found unusable (for
example no vault item for the site).

## Approval before the final click

```bash
clojure -X:run :command :approval-check \
  :approval '{:asked-at "2026-12-26T10:00:00-03:00" :answer :yes :answered-at "2026-12-26T10:05:00-03:00"}' \
  :approved-order '<order map the user approved>' \
  :current-order '<order map as the review page shows it now>'
```

Order maps carry `:item :quantity :seller :item-price :shipping :total
:arrival-date :address :card-ending :invoice-name :installments :currency
:payment-method`, and may carry more keys. Prints `:click? true` only for an
explicit `:yes`, a complete approved order and no changed key. The yes counts
only inside `:waiting-time-user-reply` minutes from `:asked-at`: an answer or a
click after that is `:expired`, and an answer before the question or in the
future, or a question in the future, is `:invalid-times`. Otherwise `:reason`
is `:not-approved` (with the `:approval` status), `:incomplete-order` (with
`:missing`) or `:ask-again` (with `:changed`, every key whose value differs or
that only one of the two orders has).

## Monthly cap and ledger

```bash
clojure -X:run :command :monthly-spend :card-ending '"0000"' :amount 199.90M :currency '"BRL"'
clojure -X:run :command :record-purchase :card-ending '"0000"' :amount 199.90M :currency '"BRL"' :site '"shop.example"'
```

The ledger (`:ledger-file`) keeps only time, card ending, amount, currency and
site. Its folder is created owner-only when missing; an existing folder keeps
its permissions. `record-purchase` always records the current time and refuses
a caller's `:at` (`{:error :unsupported-option :option :at}`). It holds an
exclusive lock on the owner-only `<ledger-file>.lock` while it reads, appends
and atomically replaces the file, so concurrent purchases are all kept; reads
need no lock because the file is only ever replaced whole. Every entry is
checked when the ledger is read (positive amount, four-digit ending, ISO time,
three-letter currency, site); one bad entry or unreadable EDN refuses the
whole ledger with `:invalid-ledger`. `monthly-spend` refuses an `:amount` that
is not a positive finite decimal number (`{:error :invalid-amount :field
:amount}`).

## Bank settlement

Read the bank's charges around the order time (for example through the bank's
MCP), then pass them as `{:id :status :amount :at}` maps, `:amount` as a
decimal string or number and `:at` as an ISO time with offset. Optional
charge keys: `:currency` and `:title` (the merchant text on the statement).
Optional order keys: `:currency` and `:merchant`.

```bash
clojure -X:run :command :settlement-check \
  :order '{:total "199.90" :placed-at "2026-12-26T12:00:00-03:00" :currency "BRL" :merchant "Example Store"}' \
  :charges '[{:id "a" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z" :currency "BRL" :title "EXAMPLE STORE"}]'
```

The payment is a charge of exactly the order total from an hour before the
order to seven days after it. Negative amounts are credits and never count as
payment. When both the order and a charge name a currency, they must match.
`:verdict` is:

- `:unknown-status` when a payment has a status the skill does not know;
- `:possible-double-charge` when two live charges of the total fall within 30
  days (`:charge-ids`), or when any other live charge in those 30 days comes
  from the order's `:merchant` (case-insensitive part of `:title`), is within
  1% of the total, or adds up to the total with other charges of the same
  title (`:review-ids`);
- `:refunded` when a live credit of the whole total falls within 30 days
  (`:credit-ids`);
- `:settled` for exactly one settled payment and nothing flagged;
- `:authorized-not-posted`, `:denied` or `:not-found-yet` otherwise.

Any verdict lists refunds of the total under `:credit-ids`. An amount that is
not a finite decimal is refused as `:invalid-charge`.

## Card security code at checkout

```bash
clojure -X:run :command :fill-card-code :site '"mercadolivre.com.br"' :card-ending '"0000"' \
  :purpose '"Pay the approved order"' \
  :approval '{:asked-at "2026-12-26T10:00:00-03:00" :answer :yes :answered-at "2026-12-26T10:05:00-03:00"}' \
  :approved-order '<order map the user approved>' \
  :current-order '<order map as the review page shows it now>'
```

Runs only after `approval-check` allowed the order: it repeats that check with
the same `:approval`, `:approved-order` and `:current-order` and refuses with
`{:status :refused :reason :not-approved :click-verdict {..}}` unless the click
is still allowed, and with `:card-not-approved` unless the approved order's
`:card-ending` is the chosen card. Then it builds the request from config and
runs Proton Pass's `fill-card-code` with the config at `:proton-pass-config`
(default `../../security/proton-pass/config.edn`, the repository layout). The
site must be a `:card-fields` entry (`{:page-origins [..] :field-origin ".."
:selector ".."}`) on `:site-allowlist` whose page origins all pass the site
check; the card comes from the same choice as `choose-card` and needs
`:proton-pass-item {:vault ".." :item ".."}`. Refusals before Proton Pass is
reached: `:missing-purpose`, `:not-approved`, `:card-field-not-configured`,
`:not-on-allowlist`, `:page-origin-not-allowlisted`,
`:card-item-not-configured`, `:card-not-approved`, or the card choice's
`:ask-user` / `:not-configured`. Proton Pass's own refusals print as
`{:error <reason>}` (for example `:wrong-card`, `:card-field-not-found`,
`:origin-mismatch`, `:parent-origin-mismatch`). A fill prints only
`{:filled :card-code :card-ending "<last four digits>"}`; the code is never
printed. Run it on the settled review page, with other tabs on the checkout
origin closed.

## Development

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
for source in $(find src -name '*.clj'); do
  clojure -M:mutate "$source" --mutate-all --test-command "clojure -M:test" \
    --test-roots test/unit,test/integration --no-coverage --max-workers 2 || exit 1
done
```
