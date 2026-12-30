# Firecrawl Web command reference

This file contains exact shell invocations. It is documentation, not an auto-registered command file.

Run from the skill directory, or give the full path of its `bb.edn`:

```bash
bb --config "$PWD/bb.edn" web help
```

Every command prints text. `--edn` or `--json` prints data instead. A refusal goes to standard error with exit status 1; as data it holds `refused` (the reason), `explanation` and details.

`--` ends the options, so words that start with a dash can follow it.

## Search

```bash
bb --config "$PWD/bb.edn" web search babashka tasks parallel
bb --config "$PWD/bb.edn" web search "site:docs.example.org install"
bb --config "$PWD/bb.edn" web search tea --limit 10 --since 2026-01-01 --country JP
bb --config "$PWD/bb.edn" web search transformers --source papers
```

| Option | Meaning |
| --- | --- |
| `--limit 1-100` | Results; every 10 cost 2 credits |
| `--country CC` | Search from this country |
| `--since`, `--until` | Dates as `YYYY-MM-DD` |
| `--site HOST` | Only this site; repeatable |
| `--category` | `developer`, `gov`, `research` or `pdf`; repeatable |
| `--source papers` | Research papers; not with `--site` or `--category` |
| `--fresh` | Ignore the saved copy |

A search that names an excluded site or address is refused; `-site:HOST`, which leaves a site out, is fine.

A search for one site whose complete manual is saved is answered from it, for free.

## Read a page

```bash
bb --config "$PWD/bb.edn" web read https://docs.example.org/guide
bb --config "$PWD/bb.edn" web read "https://docs.example.org/guide#install-linux"
```

A page longer than `:page :inline-characters` is saved and shown as passages plus an outline. The words after `#` choose the passages; without them, the last search that found the page does.

| Option | Meaning |
| --- | --- |
| `--country CC` | Read from this country only |
| `--links` | Keep links in the text |
| `--max-pages 1-1000` | Most pages of a PDF |
| `--fresh` | Ignore the saved copy |
| `--costly` | Allow a site listed in `:costly-sites` |

## Ask a page

```bash
bb --config "$PWD/bb.edn" web ask https://docs.example.org/guide --about "default port"
```

Prints only the matching passages, up to `--max-chars` (100 to 20000). The page is saved, so more questions are free. `--remote` lets Firecrawl choose the passages for 5 credits; that answer is not saved. `--country`, `--fresh` and `--costly` work as above.

## Save a manual

```bash
bb --config "$PWD/bb.edn" web manual https://docs.example.org/
bb --config "$PWD/bb.edn" web ask https://docs.example.org/ --about "default port"
```

For the root of a site, the complete text the site may publish (`llms-full.txt`) is tried first, for 1 credit. Otherwise the pages below the address are listed and read, at a credit each. A manual with more pages than `:manual :max-credits` is refused with its page count; `--max-pages` accepts more for this run. Each country has its own copy.

## Data tools (Alexandria)

```bash
bb --config "$PWD/bb.edn" web library find research papers --limit 5
bb --config "$PWD/bb.edn" web library show provider/capability
bb --config "$PWD/bb.edn" web library run provider/capability --options '{"query":"tea"}'
```

`run` obeys `:alexandria`: the mode, the highest price per call and the denied kinds of tools.

## Saved copies

```bash
bb --config "$PWD/bb.edn" web cache list
bb --config "$PWD/bb.edn" web cache clear --site docs.example.org
```

`cache clear` without `--site` deletes every copy. The ledger is kept.

## Credits

```bash
bb --config "$PWD/bb.edn" web credits
bb --config "$PWD/bb.edn" web usage --month 2026-12 --by command
```

`usage --by` groups by `command`, `day`, `site` or `country`.
