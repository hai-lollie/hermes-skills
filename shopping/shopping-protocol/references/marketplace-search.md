# Marketplace Search Techniques

Use these patterns after identifying the target and its aliases. Keep the
product type in every generic query so results do not drift into fabric scarves,
kitchen towels, napkins, or toilet rolls.

## Query fan-out

Combine brand aliases with product and commerce terms:

- Brand: official English name, spaced and unspaced transliteration, native
  script, and any documented alternative brand name.
- Product: `lenço de papel`, `lenço facial`, `soft pack`, `papel tissue`.
- Features: `sem perfume`, `200 folhas`, `200 tiragens`, `4 camadas`,
  `5 camadas`, `resistente`, `alta absorção`.
- Commerce: `atacado`, `caixa`, `kit`, `revenda`, `pacote`, `comprar`.
- Origin: `China`, `importado`, `País de origem`.

Exclude irrelevant categories when needed, for example `-toalha -guardanapo`
for facial tissues. Treat exclusion operators as backend-dependent.

## Amazon Brazil

Search `https://www.amazon.com.br/s?k=<encoded query>` in `browser_exec` and
extract cards from `[data-component-type="s-search-result"]`. Open the
canonical `/dp/<ASIN>` page for origin, scent, sheet count, pack quantity,
seller, price, and reviews. Check reviews when the title's arithmetic conflicts
with the specifications, and report the inconsistency rather than choosing the
larger marketing number.

## Mercado Livre

Search `https://lista.mercadolivre.com.br/<query-slug>` with `web_extract`.
Search engines may surface a seller storefront rather than the product. Open
that storefront with `web_extract`, then search its saved markdown for the
product name to recover the canonical `/p/MLB...` product URL. Cite the seller
page for the details it actually displays; do not imply that the product page
was read when only the storefront was accessible.

Mercado Livre can return a reCAPTCHA wall to `web_extract` and an error page
to the headless browser. When both fail, say it was not checked instead of
retrying in loops.

In `browser_exec`, `lista.mercadolivre.com.br/<slug>` works; read cards from
`li.ui-search-layout__item, .poly-card` (cards with `Internacional` ship from
abroad). Product pages show the model code (for example `EM-TH108-CJ-PK`),
seller, stock, `Envio da China/dos EUA` and `Custos estimados de importação`.
To set a delivery postcode without login: click `Enviar para ...`, then
`Escolha outra localização`, fill `Busque cidade, bairro ou endereço`, pick
the suggestion and `Confirmar`; the shown CEP may be a nearby geocoded one.
Logged-out prices may include a first-purchase free-shipping perk that does
not apply to the user's account. ML login can hit `Você alcançou o limite de
tentativas` after one vault fill: stop and report instead of retrying.

## Amazon.com to Brazil

Open the location popover (`#nav-global-location-popover-link`), set
`#GLUXCountryList` to Brazil, then click the visible popover `Done` button
(an `a-autoid-*` id). Product pages then state `This item cannot be shipped
to your selected delivery location` when international shipping is blocked.

## MadeiraMadeira (furniture)

Search `https://www.madeiramadeira.com.br/busca?q=<encoded>` in `browser_exec`
and extract cards with `a[href*=".html"]` whose text contains `R$`. On product
pages, fill `input[placeholder="Informe o CEP"]`, click the button whose text is
exactly `Calcular frete`, wait about 6 s, and read the freight price and
`Receba até` date from the body text; the CEP then persists for the session.
Always read the seller badges (`Entrega os produtos com atraso`, `Não oferece
um bom atendimento`) and the description's real dimensions: titles often omit
the depth and variants differ (for example 120x60 versus 120x80). Get a
neighbourhood-representative CEP from ViaCEP
(`viacep.com.br/ws/SP/Sao%20Paulo/<street>/json/`) and label it as a sample,
not the user's address.

## Same product, other shops

Small Brazilian furniture shops resell factory lines under their own titles.
Search the manufacturer reference code from the page (for example `"1068-M"`)
to find the maker's catalogue and other resellers; compare price, warranty and
production lead time, which can differ by weeks for the identical table.

## WAF-protected small shops

WBuy-hosted shops (challenge page `sistemawbuy.com.br/challenge-central`) and
similar return HTTP 401 to the headless browser's default user agent. Run
`cdp('Network.setUserAgentOverride', userAgent=<desktop Chrome UA>,
acceptLanguage='pt-BR')` in the session before `goto_url`; plain `curl -A
<desktop UA>` also returns the full HTML for static specs and variant SKUs.

## Furniture style matching

Run `vision_analyze` on the user's reference piece before searching, and on
each shortlisted product image. Correct a style label kindly when the photo
contradicts it (for example folk-painted decals called rococo), because the
search terms depend on it.

## Shopify shops

Shopify stores often split colour variants into separate products with
unrelated titles. From an open product page, run in-page
`fetch('/search/suggest.json?q=<model>&resources[type]=product')` and then
`fetch('<product path>.js')` to read each SKU (for example `-PK` pink,
`-BLWH` blue-white) and availability. Plain curl may return 429.

## Retailer trackers

Many shops load Meta Pixel, Google ads and analytics tags. The agent's browser
shares the user's network address, so research visits can turn into ads in
the user's social feeds. Follow config `:privacy`:

- `:tracker-blocking? true`: keep tracker hosts blocked through Hermes's
  `browser.chromium_args` (`--host-resolver-rules=MAP <tracker> ~NOTFOUND, ...`
  for Meta, Google ads/analytics, TikTok, Bing UET, Criteo, Hotjar, Clarity and
  similar). Turn it off only when a site actually breaks: drop that argument
  with `hermes config set browser.chromium_args '<json list>'`, restart the
  headless browser (find its PIDs with
  `pgrep -f '[c]hrome-linux64/chrome --remote-debugging-port'`; the bracket
  stops pgrep from matching its own shell), finish, then restore it. Verify with
  in-page `fetch('https://connect.facebook.net/en_US/fbevents.js',
  {mode:'no-cors'})` failing; `fbq` existing is only the inline stub. Shopify
  first-party web pixels (`/api/collect`) and server-side Conversions API still
  leak and cannot be blocked without breaking the shop.
- `:type-postcode-in-calculators? false`: do not type the user's postcode into
  shop freight calculators unless they ask; use a labelled sample postcode for
  the same city instead.

When clearing tracker cookies, match cookie names (`_fbp`, `_ga`, `_gcl_*`...)
and ad-only hosts, never whole domains such as linkedin.com: that logs out
saved sessions.

## Keyboard keycap fit

For non-standard layouts (Alice, 65%, split spacebars), read the board maker's
keycap size chart and confirm each odd key size (spacebar pair, shifts, extra
1u keys) in the listing's own specification, not a comparison column that may
describe a sibling product. Board makers' own sets often list compatibility,
and Shopify stores expose stock at `/collections/<handle>/products.json`.
Amazon.com with the destination country selected shows
`$X Shipping & Import Charges to <country>` on the product page.

## Shopee Brazil

Use `site:shopee.com.br` searches for exact titles, brand aliases, ply, and
sheet claims. Category or list pages can reveal a price range across several
sellers. When a full page is unavailable without login, use snippets only for
their literal title and price and mark origin, stock, and detailed specifications
as unverified.

## Temu Brazil

Regional household-paper category pages can expose direct product links and
displayed prices through `web_extract`. Recover the product URL from the
markdown rather than linking only the category when possible. Recheck dynamic
prices before finalizing and use approximate wording if they change between
checks.

## Negative findings

Say “I could not verify a current listing after searching these names on these
channels,” then name the aliases and channels. Never turn a limited search into
an absolute claim that no seller exists.
