# Shopping Protocol command reference

Exact shell invocations. Run from the skill directory. Every command prints one
EDN map. A refusal prints `{:error <reason> :field <key>}` and never the refused
value. An unexpected failure prints `{:error :internal-error :type
"<exception class>"}`, without the exception's message. Personal values live in
`config.local.edn` beside `config.edn` (git-ignored, deep-merged). The command
line always reads these two files and uses the real clock, certificate check
and Proton Pass; it refuses `:config` and `:effects` with `{:error
:unsupported-option :option <key>}`. Every command except `check-config`
refuses to run while the config has problems, printing `{:error
:config-not-ready :problems [..]}`.

`clojure -X` reads arguments as EDN, so strings need EDN quotes inside shell
quotes (`:url '"https://shop.example/p/1"'`).

Run only the `clojure -X:run :command ...` invocations below. `clojure -X` can
call any function on the classpath, so refusing `:effects` and `:config`
protects the documented commands from injected arguments, not from a caller
who can run other code. Never run `clojure -X` with another function, with
`-Sdeps`, or with an eval option.

## Setup check

```bash
clojure -X:run :command :check-config
```

Prints `{:ready? true :problems [] :warnings []}`, or every missing or
malformed key by its path, for example `{:key [:credit-cards 0 :ending]
:problem :not-four-digits}`. Problems never repeat your configured text: list
entries and `:card-fields` entries are named by position (`[:card-fields 0]`
is the first entry). A fresh install names `:site-allowlist`, `:credit-cards`,
`:delivery-addresses` and `:timezone`.

- Allowlist entries must be bare site names of at most 253 characters, each
  label at most 63 (`:not-a-site-name`), and not a public suffix themselves
  (`:public-suffix` for `com.br`, `co.jp`, `myshopify.com` or `github.io`,
  checked against the bundled Mozilla Public Suffix List).
- An entry that has public suffixes below it (`amazonaws.com` has
  `s3.af-south-1.amazonaws.com`) is not a problem but a warning:
  `{:key [:site-allowlist 1] :warning :has-public-suffixes-below}`. `check-site`
  refuses the hosts under those suffixes.
- A `:card-fields` entry whose site is off the allowlist is `:not-on-allowlist`;
  one without a non-empty `:page-origins` list is `:required`; a page origin
  that would fail `check-site` (not HTTPS, another port, a host off the
  allowlist or below a public suffix under its entry) is
  `:page-origin-not-allowlisted`.
- `:waiting-time-user-reply` must be a whole number of minutes from 1 to 1440
  (`:not-1-to-1440-minutes`); a card's `:max-spend-month` must be a positive
  amount within the amount limits below (`:not-a-positive-amount`).
- `:seller` needs `:min-sales` a whole number from 0 (`:not-a-count`),
  `:prior-sales` a whole number from 1 (`:not-a-positive-count`) and
  `:min-stars` a number from 0 to 5 (`:not-a-star-rating`).

Amounts everywhere (prices, maximums, caps, ledger and bank amounts) must be
finite decimals with at most 6 decimal places and at most 30 digits, and no
exponent above `E+6` (write `10000000`, not `1E+7`). Anything else is refused
at once, so a number such as `1E-99999999M` cannot stall a command.

## Site check (before any sign-in or purchase step)

```bash
clojure -X:run :command :check-site :url '"https://www.shop.example/p/1"'
```

`:allowed? true` only for HTTPS on the default port, a host on
`:site-allowlist` (or its subdomain) with no public suffix between the host and
its most specific allowlist entry, and a valid TLS certificate for that host.
Otherwise `:reason` is `:not-https`, `:unexpected-port`, `:not-on-allowlist`,
`:public-suffix-in-between` (for example `evil-shop.s3.af-south-1.amazonaws.com`
under the entry `amazonaws.com`: the host itself or any name between it and the
entry is a public suffix, so another customer owns it), `:malformed-url` or
`:bad-certificate` (with `:certificate` naming `:untrusted`, `:expired`,
`:not-yet-valid`, `:hostname-mismatch`, `:unreachable` or `:handshake-failed`).
`:handshake-failed` can be a transient network failure: retry once, and treat a
repeat as a refusal. Revocation is not checked: a revoked certificate that is
otherwise valid passes.

## Sellers

```bash
clojure -X:run :command :rank-sellers \
  :sellers '[{:seller-name "Tiny Shop" :sales 10 :stars 5.0} {:seller-name "Busy Shop" :sales 25000 :stars 4.6}]'
```

Optional seller keys: `:site-itself? true`, `:official-store? true` (booleans
only). Thresholds come from `:seller {:min-sales 100 :min-stars 4.0
:prior-sales 1000}`. The site itself comes first, then official stores, then
other sellers by a rating weighed by sales: `(sales * stars + prior-sales *
min-stars) / (sales + prior-sales)`, so few sales pull the rating toward
`:min-stars`. Flags: `:low-volume`, `:unknown-reputation` (sales or stars
missing), `:low-rating`, and `:invalid-reputation` (stars outside 0 to 5,
negative sales, numbers that are not finite such as NaN or infinity, values
that are not numbers, or a store flag that is not `true`, `false` or absent),
which always ranks last.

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
`:max-total` must be finite decimal numbers within the amount limits above (no
NaN, infinity or ratio such as `1/3`); anything else is refused as
`{:error :invalid-price :field <key>}`.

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
reads compatibility forms (`nº` is `no`, fullwidth letters are letters) and
writes the digits of any script as ASCII digits (`١٢٣` is `123`). It joins
postcode digit groups: when your address writes the postcode as `01234-567`,
`01234.567` or `01234567`, the checkout may show any of those or `01234 567`.
It prints `:same-address? true` only when all of these hold:

- every word, single letter (`Bloco C`) and number of the configured address
  appears in the shown one;
- the shown text has no number the configured address lacks (an extra
  delivery line fails), and no single letter it lacks (`Apto 4 B` fails when
  you configured `Apto 4`);
- a number with a letter stuck to it is its own number: `12B` matches only a
  configured `12B`, never `12, Bloco B`;
- each house, flat or block number of up to four digits follows the same word
  as in the configured text, exactly as often (`Apto 34` twice, or `Apto 12`
  added after `Rua Flores 12`, fails, and so do swapped numbers);
- the shown text has no other numeral, such as a Roman `IV`, a circled `4` or
  a superscript `2`.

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
:payment-method :site`, and may carry more keys. `:site` is the site the order
is placed on (`"shop.example"`). A field counts as missing when it is absent,
`nil`, `false`, blank text, or a NaN or infinite number. Prints `:click? true`
only for an explicit `:yes`, a complete approved order and no changed key. The
yes counts only inside `:waiting-time-user-reply` minutes from `:asked-at`: an
answer or a click after that is `:expired`, and an answer before the question
or in the future, or a question in the future, is `:invalid-times`. Otherwise
`:reason` is `:not-approved` (with the `:approval` status), `:incomplete-order`
(with `:missing`) or `:ask-again` (with `:changed`, every key whose value
differs or that only one of the two orders has).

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
need no lock because the file is only ever replaced whole. When another
purchase holds the lock for more than 10 seconds it prints `{:error
:ledger-busy}` and records nothing: run it again. The ledger and its lock must
be regular files: a link, folder, pipe or device at either path is refused
with `:ledger-not-a-file`, and the link is never replaced. Every entry is
checked when the ledger is read (positive amount in whole cents, four-digit
ending, ISO time, three-letter currency, site); one bad entry, unreadable EDN
or a file over 5 MiB refuses the whole ledger with `:invalid-ledger`.
`monthly-spend` and `record-purchase` refuse an `:amount` that is not a
positive amount in whole cents (`0.001` or `199.905` is refused, `199.900` is
fine) before anything is written: `{:error :invalid-amount :field :amount}`.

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
payment. When both the order and a charge name a currency, they must match,
ignoring letter case (`brl` is `BRL`). Statuses are read in any case and
without surrounding spaces. The known statuses are `settled`, `unsettled`,
`pending` and `authorized` (live) and `denied`, `canceled`, `cancelled` and
`reversed` (failed); any other, such as `posted`, is unknown and never guessed.
Titles and the order's `:merchant` are compared without accents, letter case,
repeated spaces or a trailing instalment mark (`*2`, ` 2/3`, ` parcela 2`).
`:verdict` is:

- `:unknown-status` when any charge in the order's currency from an hour
  before to 30 days after the order has an unknown or missing status
  (`:statuses`, and `:charge-ids` naming those charges);
- `:possible-double-charge` when two live charges of the total fall within 30
  days (`:charge-ids`), or when any other live charge in those 30 days comes
  from the order's `:merchant` (part of `:title`), is within 1% of the total,
  or is one of two to six charges with the same title that add up to the total
  (`:review-ids`). A title with more than 20 such other charges is listed
  whole under `:review-ids`;
- `:refunded` when a live credit of the whole total falls within 30 days;
- `:settled` for exactly one settled payment and nothing flagged;
- `:authorized-not-posted`, `:denied` or `:not-found-yet` otherwise.

For `:refunded`, `:settled`, `:authorized-not-posted` and `:denied`,
`:charge-ids` lists payments only: a refund found without its payment prints
`{:verdict :refunded :charge-ids [] :credit-ids ["<credit id>"]}`. Refunds of
the total are listed under `:credit-ids` whatever the verdict. An amount that
is not a finite decimal within the amount limits, or a text amount longer than
64 characters, is refused as `:invalid-charge`.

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
is still allowed, with `:card-not-approved` unless the approved order's
`:card-ending` is the chosen card, and with `:site-not-approved` unless the
approved order's `:site` falls under the same `:site-allowlist` entry as `:site`
(`www.shop.example` and `SHOP.EXAMPLE.` match `shop.example`). Then it builds
the request from config and runs Proton Pass's `fill-card-code` with the config
at `:proton-pass-config` (default `../../security/proton-pass/config.edn`, the
repository layout). The site must be a `:card-fields` entry (`{:page-origins
[..] :field-origin ".." :selector ".."}`) on `:site-allowlist` whose page
origins all pass the site check; the card comes from the same choice as
`choose-card` and needs `:proton-pass-item {:vault ".." :item ".."}`.
`:purpose` must be non-blank text. Refusals before Proton Pass is reached:
`:missing-purpose`, `:not-approved`, `:card-field-not-configured`,
`:not-on-allowlist`, `:page-origin-not-allowlisted`,
`:card-item-not-configured`, `:card-not-approved`, `:site-not-approved`, or the
card choice's `:ask-user` / `:not-configured`. Proton Pass's own refusals print as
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
