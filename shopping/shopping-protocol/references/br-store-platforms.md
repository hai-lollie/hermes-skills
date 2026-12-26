# Brazilian store platforms

Apply these when checking Brazilian own-brand shops (furniture and home goods
especially) for specifications, stock, variants and freight.

Freight widgets need a postcode (CEP): use the chosen `:delivery-addresses`
entry only when config `:privacy :type-postcode-in-calculators?` allows it,
otherwise a labelled sample CEP for the same city.

## Tok&Stok
- Listing pages use `?page=N`; collect every page and treat 'Produto indisponível'/'Esgotado' tiles as out of stock.
- Use `web_extract` on a `/p` page to get the server-rendered spec table, materials and description. Browser tab clicks toggle the accordions and hide content.
- Read the dimension table carefully. 'Largura aberto' is the length, and the 'fechado' values describe the box.
- The CEP freight widget triggers a 'Deseja alterar sua região?' modal and has returned no quote, even after the region change. Report freight as not verified, and note which region the shown prices are for.

## Westwing
- Category grid has a server endpoint you can fetch with curl: `/on/demandware.store/Sites-Westwing-Site/pt_BR/Search-ShowAjax?cgid=10015&srule=highlight&start=N&sz=60`. cgid 10015 is mesas de jantar. Parse the `/p/...html` links from it.
- Product pages are about 5 MB and the browser often times out. Wait about 10 s after `goto_url`, then use short `js()` calls.
- Specs load only when you click the 'Medidas e informações técnicas' button, then read `innerText`.
- Freight: click 'Calcular frete', focus `input[name=postalCode]`, type the digits with CDP key events, then click the visible 'Calcular frete' again. The result shows 'Valor do frete' and a delivery date range.
- Pages name no seller. The brand line shows 'Westwing Collection/Essentials' for own-brand items.

## Homedock (Shopify)
- Use `/collections/<handle>/products.json?limit=250` for the catalogue and vendors (Móveis Província, Carmo Móveis…). The dimensions are on the product page under 'Medidas do produto'.
- The freight widget accepts `fill_input` on `input[name="shipping_address[zip]"]` and the nearby button click. It returns the price, and the lead time appears only in the cart.

## Tray stores (Móvel5, Made Wood, Imagine Móveis, Crie Móveis, Kadicaza…)
- Footer says "Tecnologia Tray". Public JSON: `/web_api/products?limit=50&page=N` (paging.total), `/web_api/products/<id>`, `/web_api/products/variants?product_id=<id>&limit=50` give names, descriptions, per-variant price/promotional_price/availability even when the page shows "Carregando...". Scan whole catalogues for a keyword (the user's own feature words) in name+description.
- Freight: fill `#cep1`/`#cep2` (or `#zip` then the form button); select required variations first or it says "selecione as variações".
- The same factory design is resold under many names: search the maker's reference code and compare the resellers. Prices for one design have differed two to three times.

## Magazord stores (Tommy Design, Le Mobel, Casa Huma, Mil Tons)
- Freight: `fill_input('#cep', '<CEP>')` then click the button whose text is `OK`.

## Desmobilia (Vnda)
- Product pages render 'Dimensões' in plain text. To get a size variant's price, click the size label, for example '140x90'.
