# Shopping Protocol command reference

Exact shell invocations. Run from the skill directory. Every command prints one
EDN map. A refusal prints `{:error <reason> :field <key>}` and never the refused
value. Personal values live in `config.local.edn` beside `config.edn`
(git-ignored, deep-merged). The command line always reads these two files and
uses the real clock, certificate check and Proton Pass; it refuses `:config`
and `:effects` with `{:error :unsupported-option :option <key>}`.

`clojure -X` reads arguments as EDN, so strings need EDN quotes inside shell
quotes (`:url '"https://shop.example/p/1"'`).

## Setup check

```bash
clojure -X:run :command :check-config
```

Prints `{:ready? true :problems []}`, or every missing or malformed key by its
path, for example `{:key [:credit-cards 0 :ending] :problem :not-four-digits}`.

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
come from `:seller {:min-sales .. :min-stars ..}`.

## Prices (Pix and card)

```bash
clojure -X:run :command :price-total \
  :offer '{:card-price 120.00M :pix-price 108.00M :quantity 2 :shipping 15.50M :import-taxes 0 :units-per-pack 10}' \
  :max-total 300
```

Prints the card (1x) and Pix totals and unit costs, `:pix-saving`, and
`:verdict` `:within-max`, `:over-max` (with `:over-by`) or, without
`:max-total`, `:confirm-prices-with-user`.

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
printed. `:sign-in-route` treats `:proton-pass` as available when `pass-cli` is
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
its permissions.

## Bank settlement

Read the bank's charges around the order time (for example through the bank's
MCP), then pass them as `{:id :status :amount :at}` maps, `:amount` as a
decimal string or number and `:at` as an ISO time with offset:

```bash
clojure -X:run :command :settlement-check \
  :order '{:total "199.90" :placed-at "2026-12-26T12:00:00-03:00"}' \
  :charges '[{:id "a" :status "settled" :amount "199.90" :at "2026-12-26T15:01:00Z"}]'
```

`:verdict` is `:settled`, `:authorized-not-posted`, `:denied`,
`:possible-double-charge`, `:unknown-status` or `:not-found-yet`.

## Card security code at checkout

```bash
clojure -X:run :command :fill-card-code :site '"mercadolivre.com.br"' :card-ending '"0000"' \
  :purpose '"Pay the approved order"'
```

Builds the request from config and runs Proton Pass's `fill-card-code` with the
config at `:proton-pass-config` (default `../../security/proton-pass/config.edn`,
the repository layout). The site must be a `:card-fields` entry
(`{:page-origins [..] :field-origin ".." :selector ".."}`) and on
`:site-allowlist`; the card comes from the same choice as `choose-card` and
needs `:proton-pass-item {:vault ".." :item ".."}`. Refusals before Proton Pass
is reached: `:missing-purpose`, `:card-field-not-configured`,
`:not-on-allowlist`, `:card-item-not-configured`, or the card choice's
`:ask-user` / `:not-configured`. Proton Pass's own refusals print as
`{:error <reason>}` (for example `:wrong-card`, `:card-field-not-found`,
`:origin-mismatch`, `:parent-origin-mismatch`). A fill prints only
`{:filled :card-code :card-ending "<last four digits>"}`; the code is never
printed. Run it only after `approval-check` allowed the order, on the settled
review page, with other tabs on the checkout origin closed.

## Development

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
for source in $(find src -name '*.clj'); do
  clojure -M:mutate "$source" --test-command "clojure -M:test" \
    --test-roots test/unit,test/integration --no-coverage --max-workers 2 || exit 1
done
```
