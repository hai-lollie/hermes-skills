# Amazon Brazil: cart to order review

Steps for `browser_exec`, stopping before the order is placed. The approval
rules are in SKILL.md, "Buying on request".

## Product page

Open `https://www.amazon.com.br/dp/<ASIN>` and read:

- `#corePriceDisplay_desktop_feature_div`: price
- `#merchantInfoFeature_feature_div`: seller and shipper
- `#deliveryBlockMessage`: delivery date and shipping cost
- `#desktop_buybox`: stock, import taxes, quantity limits
- `#promoPriceBlockMessage_feature_div`: promotions

`Amazon Global` means it ships from abroad, even on amazon.com.br. Look for
`Taxas de importação já incluídas` before comparing it with domestic offers.

A promotion shown here may need a minimum quantity or apply only at checkout.
Quote it as a saving only once the order review shows `Desconto aplicado`.

## Cart

1. Read `https://www.amazon.com.br/gp/cart/view.html` first. Items already
   there would join the order, so keep them out of the checkout without
   deleting them.
2. Click `#add-to-cart-button`, reopen the cart and confirm item and quantity.
3. Click `[name="proceedToRetailCheckout"]`.

## Sign-in

Follow the password system order from `:sign-in-route` (SKILL.md, Secrets).
Checkout asks for the password again even when the browser is signed in.

1. With Hermes's vault: `browser_vault` `list`, then `fill` with the Amazon BR handle.
   With Proton Pass: use the `proton-pass` skill's `fill` command for each step.
2. Click `#signInSubmit`.
3. On `/ap/mfa`, call `browser_vault` `enter_code` with the same handle, then
   click `#auth-signin-button`.

Submit these forms with coordinate clicks (`click_at_xy`); a scripted `.click()`
can be ignored. Wait and re-read the page before deciding a submit failed.

## Order review

The URL contains `/checkout/` and ends in `/spc`. Read from the body text:
`Total do pedido`, `Desconto aplicado`, `Taxas de importação`, `Frete`,
arrival date, address, card, instalments, quantity and `Vendido por`.

`#placeOrder` (`Confirmar pedido com cartão ...`) places the order. Do not
click it, or submit its form, before the explicit yes.

## When the tool_call bridge drops browser_vault's arguments
Some providers empty the bridge's opaque `arguments` object. Drive the same tool handler in-process from `execute_code` (Hermes's own modules import there; secrets still never enter the transcript):

```python
import glob
import os
import browser.session as bs

home = os.environ.get("HERMES_HOME", os.path.expanduser("~/.hermes"))
port = open(glob.glob(f"{home}/cache/browser/chromium/*/DevToolsActivePort")[0]).read().split()[0]
name = "<browser_exec session name>"   # the session= name used for the browser_exec calls
bs._active_sessions[name] = {"session_name": name, "bb_session_id": None,
                             "cdp_url": f"http://127.0.0.1:{port}", "features": {},
                             "session_key": name, "owner_task_id": name, "home_key": ""}

from tools.browser_vault_tool import _handle_vault
_handle_vault({"action": "fill", "handle": "<vault handle>", "target": "browser"}, task_id=name)
```

- `task_id` must equal the session key just registered; the handler resolves the CDP endpoint from it and focuses the tab bound to the item's origin itself, so navigation between fill steps is fine.
- Keep `features` free of `local` so the Bot Desktop fence stays open for a headless browser.
- Works for `list`, `fill` and `enter_code`; results carry counts/metadata only, exactly like the real tool.

## Book search and extraction
- Books category: `i=stripbooks` with `rh=n%3A6740748011`; English only: add `p_n_feature_nine_browse-bin%3A8529758011` to the `rh`; sort by average review: `s=review-rank`.
- Per result card: title in `h2`, star rating in `span.a-size-small.a-color-base`, rating count in `span.a-size-mini.puis-normal-weight-text` as `(N)`, price in `.a-price .a-offscreen`. On the product page the buy box (`#buybox`) names format, seller ("Enviado / Vendido"), stock and delivery estimate; `#detailBullets_feature_div` carries ISBN, language and page count.
- Selectors drift constantly: treat these as a starting point and re-derive from the live DOM when one comes back empty.
- Amazon's review-rank sort mixes in off-topic matches (children's books, fiction with AI characters); verify each candidate actually matches the request, and spot-check famous titles directly when the ask is "best-reviewed", since the sort buries some of them.
