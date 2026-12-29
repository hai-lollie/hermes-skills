# Mercado Livre: cart to order review

Steps for `browser_exec`, stopping before the order is placed. The approval
rules are in SKILL.md, "Buying on request".

## Cart

1. Check the session at `https://myaccount.mercadolivre.com.br/purchases/list`
   (sign-in rules: SKILL.md, "Mercado Livre sign-in").
2. On each product page set the quantity first (the `Quantidade: 1 unidade`
   button opens the options; its `(N disponíveis)` is the seller's stock), then
   click `Adicionar ao carrinho`. Quote shipping and total from the cart at the
   real quantity, because free shipping depends on the amount and the product
   page's one-unit figures can differ.
3. Open `https://www.mercadolivre.com.br/gz/cart/v2`. Older items can sit there
   unselected. Leave them, and confirm that only the requested items are checked
   and that each one's quantity, `Continuar (N)` and the subtotal match the
   request. In a script, click `Continuar (N)` only on that match, so a changed
   cart or a login page stops the script.
4. A redirect to `/login/identification` or `/gz/account-verification` means
   the session was signed out. Sign in again, then re-read the cart and the
   whole review page; nothing read before the sign-out counts as final.

## Review page

`Continuar (N)` opens `/checkout/review/onestep`. Read address, each shipment's
date and cost, payment method, billing data and total.

- The preselected delivery can be a paid faster one even when the product page
  advertises free shipping. Show the free and the paid dates with their prices.
- `Faturamento` is the name on the invoice. `Alterar`, then `Adicionar novos
  dados`, takes CPF, first and last name. Check on every order that it matches
  config `:buyer :invoice-name`; when it does not, type the first and last name
  from that key, split where the user's tax record splits it. Follow any
  invoice-name rule in the user's `:skill-steer` file. While the name is still
  wrong, do not ask for the final approval: tell the user what blocks it.
- The page has several `Alterar` links, and they are `span[role=link]`, so
  `button` and `a` selectors miss them. The billing one is
  `#billing-info-footer-label`; `Alterar endereço` belongs to the address.
- The billing block shows the buyer's name and full CPF. Mask the CPF
  (`\d{3}\.\d{3}\.\d{3}-\d{2}`) in any page text a script prints, because it
  otherwise lands in the transcript.
- A warranty offer (`/protections/hub/attach`) can open before the review page.
  Click `Agora não`.
- Set delivery and billing first, because changing them can reset the card.
- `Pagar e finalizar` places the order. Never click it before the explicit yes.

## Choosing the card

1. The review lists only recommended methods. Click `Mostrar todos` to see every
   saved card, and match the last four digits.
2. The list comes in two layouts. With a `button` inside the card's `li`, click
   it. With radio buttons, click the `input` itself, then the first `Continuar`.
   The instalments page works the same way.
3. Choose the instalments. Only totals equal to `1x` are interest-free. On the
   one-page review, picking the card's radio button leaves `Escolher parcelas`
   open: click it and choose the approved instalments before the final button.
   Otherwise `Pagar e finalizar` opens the instalments panel (frame
   `/checkout/payments/onestep`) instead of placing the order. For a payment
   in full, the review is complete once `Você pagará` reads `1x R$ <total>`.
4. If clicks seem ignored, the tab may be hidden, so its state reads stale. Run
   `cdp("Page.bringToFront")` and re-read before clicking again.
5. A saved card can still ask for `Código de segurança`, in an iframe served by
   `mercadopago.com`. Fill it from Proton Pass with this skill's
   `fill-card-code` command (see `command.md`). It prints only the outcome, and
   refuses before the approval, when the saved card ends in other digits or
   when the field is not inside a Mercado Livre page. If it refuses, the user can finish in the Mercado
   Livre app, where the cart is already filled.
6. `Continuar` returns to the review page. Confirm card, `1x` and total there.

## After the final click

A bank check can open (`/auth/card/validation/pages/threeds/`, "Conclua a
validação do seu banco"). When it opens, notify the user at once: it shows a
countdown of about 2 to 3 minutes, and within that time the user must open
their bank's app and approve or deny the payment there. Click nothing in the
browser; the page updates by itself once the user answers. If the time runs
out, the payment is denied.

Afterwards, check the order and the bank's charges (`settlement-check`, see
SKILL.md, "After an approved purchase"). If no charge exists, tell the user and
retry the payment on the same order from its payment-update link, never by
placing a second order, and notify the user again when the bank check opens
for that retry. `/checkout/finisher/feedback` with `Compra aprovada` is the
result page, and its `purchase_id` is the order number. Items from two sellers
can appear as one bank charge under one seller's name.

## Order page and parcels

- Open the order by its number:
  `https://myaccount.mercadolivre.com.br/post-purchase/my-purchases/<purchase_id>/status`.
  Do not take the first link of the purchases list, which can be another order,
  and check the number under `Detalhes da transação`.
- One purchase can be split into several parcels, each with its own date. The
  links under `Próximas entregas` carry `packId=<id>` and `orderId=<id>`: keep
  both, because without them the page can redirect to the list, above all once
  the parcel is delivered and listed under `Histórico de compras`. Treat
  purchase plus pack as the parcel's identity, never one list row as one order.
- Read the status from the headline and the sentence under it (`Chegará entre
  ...`, `O vendedor está preparando sua compra`). `Compra confirmada`, `Em
  preparação`, `A caminho` and `Entregue` are progress-bar labels that are
  always on the page, not events.
- When the shop sends the user no shipping mail, add each parcel with
  `package-tracker`'s `:add-order` ("Track an order that sends no mail").
