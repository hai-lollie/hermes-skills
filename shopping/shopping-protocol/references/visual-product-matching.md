# Visual Product Matching

Use visual search when a shopping photo has no readable brand or model text.
It supplies candidate names, not proof of an exact match.

## Crop and search

1. Crop each requested object tightly with PIL and save an absolute-path JPEG
   or PNG. Include the whole object, but exclude neighbouring accessories and
   as much of the room as possible. Whole-scene searches often return only the
   aesthetic or a dominant object.
2. Run `vision_analyze` on the crop for logos, layout, shape and distinguishing
   features. Keep observations separate from guesses.
3. For an additional model candidate, prefer a model that reads images:
   - First check whether the current model can read images (for example, run
     `vision_analyze` on the crop and see whether it describes it). If it can,
     use it to compare the crop with candidate product photos.
   - If it cannot, check whether the user has another configured model or
     vendor with image input, and use that one for the comparison.
   - Only as a last resort, open `https://www.bing.com/visualsearch` with
     `browser_exec` and upload the local crop through its file input:

   ```python
   root = cdp('DOM.getDocument', depth=1)
   node = cdp(
       'DOM.querySelector',
       nodeId=root['root']['nodeId'],
       selector='input[type="file"]',
   )
   cdp(
       'DOM.setFileInputFiles',
       files=['/absolute/path/to/crop.jpg'],
       nodeId=node['nodeId'],
   )
   ```

   Wait for navigation, then read the result title, visual matches and product
   links with `page_info()` and `js("document.body.innerText")`. Reverse-image
   results, from Bing or any other engine, are leads only, never proof of a
   match.
4. Search the candidate model plus the observed colour, layout and feature
   terms. Compare manufacturer and retailer images before naming it to the user.
5. Search each object independently. A crop containing several items can make
   the visual engine identify a calculator, wrist rest or decoration instead of
   the requested keyboard or mouse.

## Confidence and reporting

- Call a result **exact match** only when visible markings or a distinctive
  combination of layout, colours and features agree with the product images.
- Call it a **strong visual match** when the family and design agree but the
  screenshot cannot establish the regional variant, switch, generation or
  connectivity. Link the appropriate local variant without calling it proven.
- Call it a **similar product** when only the silhouette or aesthetic agrees.
  Say which detail remains uncertain and offer the current version separately
  from the photographed generation.
- Do not let a confident visual-search label override contradictory visible
  evidence. Recrop the target or retain uncertainty instead.
- Use candidate names as marketplace queries, then verify live price, seller,
  stock, warranty and delivery on the product page. Visual-search shopping
  cards are leads, not current availability evidence.
