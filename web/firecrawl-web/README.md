# Firecrawl Web for Hermes Agent 🔎🌸

Web search and page reading that hand your agent **a few good passages instead of whole pages**. Long pages and manuals are saved on your disk and questioned for free, and a monthly credit limit keeps the bill predictable ✨

## What it does

- **Searches** with short passages per result
- **Reads** pages as clean text; a long one opens with the passages it was wanted for and an outline
- **Answers** a question with the matching passages of a page only
- **Saves manuals**: download a documentation site once, question it for a month
- **Counts credits** in a local SQLite ledger and refuses past your monthly limit
- **Keeps away** from your local network, VPN addresses, stores, and addresses that carry secrets
- **Shares the account politely**: jobs of this skill running at once stay within the pages your plan allows
- **Finds data tools** in Firecrawl's Alexandria library, free ones only by default

Everything works from the terminal. A small Hermes plugin also puts it behind `web_search` and `web_extract`, and adds `web_ask`.

## Requirements

- [Hermes Agent](https://hermes-agent.nousresearch.com/docs/)
- [Babashka](https://github.com/babashka/babashka#installation) (`bb`)
- [`sqlite3`](https://www.sqlite.org/download.html), the SQLite command-line program. Without it, paid calls are refused, because they could not be counted
- A [Firecrawl](https://www.firecrawl.dev/) account and API key
- For the tests: a Java JDK and the Clojure CLI

```bash
sudo dnf install sqlite        # Fedora
sudo apt install sqlite3       # Debian, Ubuntu
brew install sqlite            # macOS, which usually has it already
sqlite3 --version && bb --version
```

## Install

Make the skill visible to Hermes as described in the [repository README](../../README.md), then create your settings:

```bash
cd web/firecrawl-web
if [ ! -e config.local.edn ] && [ ! -L config.local.edn ]; then
  cp config.local.example.edn config.local.edn
fi
chmod 600 config.local.edn
```

`config.local.edn` is ignored by git. Open it and set the two settings without a default: `:api-key-command`, a command that prints your key, and `:budget :timezone`, which decides when a month starts. Then check that everything works:

```bash
bb --config "$PWD/bb.edn" web credits
```

### Turn on the Hermes plugin

```bash
HOME_DIR="${HERMES_HOME:-$HOME/.hermes}"
mkdir -p "$HOME_DIR/plugins/web"
ln -s "$PWD/hermes-plugin" "$HOME_DIR/plugins/web/firecrawl-web"
hermes plugins enable web/firecrawl-web
hermes config set web.search_backend firecrawl-web
hermes config set web.extract_backend firecrawl-web
```

Start a new session afterwards. When the skill refuses a search, for example past the monthly limit, Hermes asks its free services instead, as long as `web.keyless_fallback` and `web.keyless_rescue` are on.

**Way back:** set both backends to an empty text. The plugin can stay.

## Settings

Your `config.local.edn` is laid over [config.edn](config.edn). The lists `:excluded-sites`, `:allowed-sites` and `:alexandria :deny` add up; anything else you set replaces the default.

| Setting | Default | Meaning |
| --- | --- | --- |
| `:budget :max-credits-per-month` | `800` | Credits this skill may use in a calendar month; `nil` for no limit |
| `:budget :credit-floor` | `500` | Stop when the whole account would have fewer credits left, by a balance up to 15 minutes old; `nil` for none, for example with automatic top-ups |
| `:concurrency :max` | `:auto` | Pages read at once. `:auto` asks Firecrawl for your plan's number once a day; or write a number |
| `:concurrency :leave-free` | `1` | Places left for other programs that use the account |
| `:region :read` | `["US"]` | Countries to read from, in order; the next is tried when a page fails |
| `:region :search` | `"US"` | Country to search from |
| `:page :inline-characters` | `6000` | A longer page is shown as passages and an outline; at least 100 |
| `:page :max-pages` | `20` | Most pages of a PDF to read, at a credit each |
| `:cache :min-bytes` | `5000` | Shorter pages are not saved |
| `:cache :ttl-hours` | page 24, search 1, manual 720, tool 24 | How long a copy is fresh |
| `:cache :host-ttl-hours` | `{}` | Another time for one site, such as `{"news.example" 1}` |
| `:cache :max-total-bytes` | 500 MB | The least recently used copies go first |
| `:manual :max-credits` | `50` | Refuse a manual with more pages, naming their number. Looking for the pages costs up to 2 credits more |
| `:alexandria :mode` | `:free` | `:off`, `:free` tools only, or `:paid` up to `:max-credits-per-call` |
| `:costly-sites` | five social networks | Sites with their own price; refused without `--costly` |
| `:excluded-sites` | six large marketplaces | Never opened, subdomains included. A search of the whole web may still list one, with its short passage |
| `:allowed-sites` | `aws.amazon.com` | Exceptions to the excluded sites |

This machine, private and VPN networks, local names, and addresses holding a password or token are always excluded. No setting changes that.

Two things only show after Firecrawl has opened a page, so the skill cannot prevent them, only withhold the result:

- **Redirects.** When an allowed address leads to an excluded site, nothing of that page is shown or saved, but Firecrawl has visited it.
- **Meaning.** The skill recognises addresses and the usual names of secrets, not a secret written in plain words.

## Privacy

- Firecrawl receives your search words and the addresses you read. Keep private matters out of both.
- The ledger stores the site, cost and time of a call, never the search words or the full address.
- Saved copies hold page text, addresses and search words. They live in `${HERMES_HOME}/cache/firecrawl-web`, a folder that must be private to your user (`chmod 700`), or it is refused; `bb web cache clear` deletes them.
- The API key is read when needed, sent only to `:api-url`, and never printed. Redirects are not followed.

## Limits worth knowing

- Passages are matched by word, not by meaning. A question that uses other words than the page may miss.
- The limit rests on Firecrawl's published prices: the highest expected cost is reserved before a call and the real one booked after it. If Firecrawl ever charged more than its price list, that call would still be counted in full, and the next one refused.
- The limit covers this skill only. A cloud browser on the same account is not counted, but `:credit-floor` sees it.
- `:credit-floor` is a safety margin, not an exact stop: several jobs that start together may each see the same balance and go a few credits below it. The monthly limit is exact.
- When Hermes ends a read that took too long (110 seconds), its highest cost stays counted, 20 credits by default.
- After you exclude a site, clear the manuals you saved before (`bb web cache clear`): a saved manual does not remember which of its pages led elsewhere.
- Each Hermes home has its own ledger, so two profiles count separately.

## Development

```bash
clojure -M:test                  # unit and flow tests, against a stand-in server
clj-kondo --lint src test
bash hermes-plugin/run-tests.sh  # plugin tests, with the Python that runs Hermes
```

No test calls Firecrawl or spends credits. See [command.md](command.md) for every command.
