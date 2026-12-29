# Brazilian store platforms

Apply these when checking Brazilian own-brand shops for specifications, stock, variants and freight. Recognise the platform from the page first: its footer, its script hosts or its URL paths.

Freight widgets need a postcode (CEP): use the chosen `:delivery-addresses`
entry only when config `:privacy :type-postcode-in-calculators?` allows it,
otherwise a labelled sample CEP for the same city.

## Any platform
- Listing pages often use `?page=N`: collect every page and treat 'Produto indisponível'/'Esgotado' tiles as out of stock.
- Use `web_extract` on the product page for a server-rendered spec table, materials and description. Browser clicks on tabs can toggle accordions and hide content.
- Read the dimension table carefully: 'aberto' and 'fechado' values describe the product in use and folded or boxed.
- A freight widget can ask to change the region ('Deseja alterar sua região?') and still return no quote. Report freight as not verified, and note which region the shown prices are for.
- The same factory design is resold under many names: search the maker's reference code and compare the resellers. Prices for one design have differed two to three times.

## Salesforce Commerce Cloud
- URLs hold `/on/demandware.store/`. The category grid has a server endpoint you can fetch with curl: `/on/demandware.store/Sites-<site>-Site/pt_BR/Search-ShowAjax?cgid=<category id>&srule=highlight&start=N&sz=60`. The category page's own links carry its `cgid`. Parse the `/p/...html` links from it.
- Product pages can be several MB and time out in the browser. Wait about 10 s after `goto_url`, then use short `js()` calls.
- Specs may load only after a click on the measurements button ('Medidas e informações técnicas'); then read `innerText`.
- Freight: click 'Calcular frete', focus `input[name=postalCode]`, type the digits with CDP key events, then click the visible 'Calcular frete' again. The result shows 'Valor do frete' and a delivery date range.

## Shopify
- Use `/collections/<handle>/products.json?limit=250` for the catalogue and vendors. Dimensions are on the product page.
- The freight widget accepts `fill_input` on `input[name="shipping_address[zip]"]` and the nearby button click. It returns the price; the lead time may appear only in the cart.

## Tray
- Footer says "Tecnologia Tray". Public JSON: `/web_api/products?limit=50&page=N` (paging.total), `/web_api/products/<id>`, `/web_api/products/variants?product_id=<id>&limit=50` give names, descriptions, per-variant price/promotional_price/availability even when the page shows "Carregando...". Scan whole catalogues for a keyword (the user's own feature words) in name+description.
- Freight: fill `#cep1`/`#cep2` (or `#zip` then the form button); select required variations first or it says "selecione as variações".

## Magazord
- Freight: `fill_input('#cep', '<CEP>')` then click the button whose text is `OK`.

## Vnda
- Product pages render 'Dimensões' in plain text. To get a size variant's price, click the size label.
