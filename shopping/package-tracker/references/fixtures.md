# Real Mail Fixtures

Use real Proton Mail examples to expand parser coverage without publishing personal or shipment data.

## Collection and sanitization

1. Search read-only for shipping terms in both languages and select messages from several merchants and regions. Read each selected envelope immediately, because numeric IMAP IDs can be reused across sessions or searches.
   Search merchant sender domains and user labels when a marketplace name returns platform noise; storefront, marketplace and sender identities can differ. Name the fixture for its region and evidence shape, never for the shop: where somebody buys is personal.
2. Preserve the raw shape that affects extraction: `text` versus `html`, subject labels, order and tracking labels, bilingual content, relative dates and sender names.
3. Replace sender addresses, message IDs, order numbers, tracking codes, customer IDs and product names with synthetic values. Remove recipients, headers, personal names, postal addresses, attachments, signed links and tracking pixels. Replace shop names with invented ones of the same shape (capitals, accents, number of words, a trailing country), and the send time with a round synthetic moment. Keep a real name only for a carrier, a parcel service or a marketplace that the parser must recognise. Use `example.invalid` for sender and link domains, except when the parser deliberately derives merchant or carrier identity from a public carrier domain: keep only that public domain with a synthetic local part and document why the test needs it, never a real contact address.
4. Keep only fields needed by the test. Do not paste an entire raw message when a representative HTML fragment preserves the same parser path.
5. Store fixtures under `test/fixtures/proton/` with names such as `shop_us_shipped.json`, or the carrier and region. Add integration expectations for merchant, order, carrier, tracking code, status and estimated delivery, including intentionally absent fields.
6. Scan the publishable tree for every original identifier and recipient pattern before committing. Run the full unit and integration suites afterward.

## Regression value

Prefer one fixture per distinct mail shape rather than duplicates from the same merchant. Include negative evidence when wording describes a future event rather than a completed status, and cover yearless or sent-at-relative dates when real mail uses them. Add pre-shipment confirmations and carrier-like labels without real tracking codes when they exercise lifecycle or false-positive boundaries.
