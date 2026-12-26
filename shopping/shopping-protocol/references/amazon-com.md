# amazon.com playbook

## Sign-in and origin
- Open `https://www.amazon.com/` and follow its live sign-in link, then read the form before filling. Amazon sign-in URLs carry workflow parameters, so do not rely on a bare remembered URL.
- Use only the vault item whose origin is exactly `https://www.amazon.com`. The Amazon BR item is not interchangeable because vault fills are origin-bound. A vault entry saved as `https://amazon.com` does not match the live sign-in host; the bare host redirects to `www`.
- Use coordinate clicks for sign-in submits. If the raw submit input is hidden, tiny or off-viewport, normalize the window and click its visible `.a-button` wrapper instead, because the input's own coordinates may not receive the click.
- Verify the signed-in greeting and inspect the whole page for challenges. A greeting can appear alongside a CAPTCHA, so the greeting alone does not clear checkout.
- If Amazon's automatic `Verifying browser capabilities` page stalls in a headless browser, retry once in a visible (headed) browser session on the host, which can load the live sign-in form without the user operating the window. Restore temporary launch settings afterward. Do not evade the check, and stop if it becomes a user-only challenge.
- An `I am human` image or puzzle CAPTCHA is a user-only security step: ask the user to solve it in the host's visible browser, and never bypass it. Only a plain clickable check box of a bot check (such as Cloudflare's) may be clicked, as SKILL.md, Safety, describes.

## Book selection
- Search books with `https://www.amazon.com/s?k=artificial+intelligence&i=stripbooks&s=review-rank`.
- Extract each result's ASIN, title, star rating, rating count, displayed format and price. Open the product page to verify Language: English, exact edition, format, condition, seller, stock and delivery.
- Review-rank mixes formats and off-topic titles. For an unspecified format, choose an edition whose full checkout flow can obey the review-page checkpoint.
- Kindle pages can expose only `Buy now with 1-Click`, which is a final purchase action, not a checkout-review step. Do not click it during legwork. Prefer an eligible print edition when the protocol requires a review page.
- When a higher-rated edition exceeds the cap or cannot reach a review page, describe the substitute as the best eligible print candidate, not the best-reviewed book overall, so the ranking tradeoff stays explicit.
- For print books, verify `Shipper / Seller`, quantity 1, new condition, and free or paid delivery in the buy box. Do not accept used copies or add-ons unless the user explicitly asked.
- Check the checkout total, including shipping and tax shown at checkout, against the user's maximum with `price-total`, which compares only amounts in the same currency. A maximum in another currency than the offer stops with `:currency-mismatch`: never convert it with an exchange rate yourself; ask the user for a maximum in the offer's currency.
