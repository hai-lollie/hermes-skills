# Hermes Skills 🌸✨

A little atelier of reusable skills for [Hermes Agent](https://hermes-agent.nousresearch.com/docs/), the open-source AI agent framework from Nous Research. Each skill bundles operating instructions, Clojure source, tests, and safety rules into one reusable recipe 🎀

Every skill has a `SKILL.md` for Hermes, a `README.md` for setup and usage, and usually a `command.md` for its exact command-line interface. Skills that build on another skill list it under **Requires**. Install the dependencies too, keeping their relative paths so Clojure's `:local/root` references continue to work.

Looking for a machine-readable map? See [llms.txt](llms.txt) for direct links to every skill guide, command reference, and reference document 💫

## The skill shelf 🌷

| Skill | Path | Requires | Description |
| --- | --- | --- | --- |
| [Email Reader](email/email-reader/README.md) | `email/email-reader` | | Searches and reads mail through injected providers, with provider-neutral messages, resumable pagination, explicit coverage gaps, and opt-in marking as read. |
| [Firecrawl Web](web/firecrawl-web/README.md) | `web/firecrawl-web` | | Searches and reads the web through Firecrawl with short passages, saved copies, questions over whole manuals, and a monthly credit limit. Includes a Hermes plugin. |
| [Newsletter Unsubscribe](email/newsletter-unsubscribe/README.md) | `email/newsletter-unsubscribe` | Email Reader | Finds frequent newsletter senders, extracts verified unsubscribe links, and prepares an approval report for unsubscribe or Trash actions. |
| [NFe Archiver](productivity/nfe-archiver/README.md) | `productivity/nfe-archiver` | Email Reader, Proton Drive Handler | Reads Brazilian fiscal PDFs from email, names and classifies them, and archives verified uploads with durable pending state. |
| [Obsidian](productivity/obsidian/README.md) | `productivity/obsidian` | | Reads, searches, and edits Obsidian-style Markdown notes with configurable shared-memory pointers, validated paths, and privacy boundaries. |
| [Obsidian Knowledge](productivity/obsidian-knowledge/README.md) | `productivity/obsidian-knowledge` | | Indexes and searches Markdown vaults with incremental EDN persistence, ranked results, and bidirectional wiki-link navigation. |
| [Package Tracker](shopping/package-tracker/README.md) | `shopping/package-tracker` | Email Reader | Reads shipping email, extracts delivery updates, deduplicates shipment state, and delivers only new or changed notifications. |
| [Proton Drive Handler](file-management/proton-drive-handler/README.md) | `file-management/proton-drive-handler` | Proton Pass for the browser fallback | Provides Proton Drive navigation, metadata, uploads, downloads, PDF reading, SHA-256 verification, and configurable duplicate handling. |
| [Proton Pass](security/proton-pass/README.md) | `security/proton-pass` | | Reads credentials through an AI agent token, keeps the session alive, and fills browser sign-in forms without exposing secrets in the transcript. |
| [Shopping Protocol](shopping/shopping-protocol/README.md) | `shopping/shopping-protocol` | Proton Pass | Sources and buys online with allowlisted HTTPS sites, ranked sellers, price and budget checks, and explicit approval of the exact order before the final click. |
| [Todoist Weekly Deadlines](productivity/todoist-weekly-deadlines/README.md) | `productivity/todoist-weekly-deadlines` | | Shows today's top Todoist tasks, picked by configurable strategies, and the deadlines of the week as one card on Conduit's Pulse screen (up to 50 rows), or all of them as text. Includes a Hermes plugin. |
| [Unanswered Email Follow-up](email/unanswered-email-follow-up/README.md) | `email/unanswered-email-follow-up` | Email Reader | Finds older unanswered threads, assembles their context, and prepares language-matching summaries and reply drafts without sending or modifying mail. |

Only the skills listed above are published here. Other local Hermes skills are not part of this project.

## Gather the core ingredients 🧪

Most skills run on the Java Virtual Machine through the Clojure CLI. Install these before choosing a discovery method:

| Ingredient | Why you need it | Install or check |
| --- | --- | --- |
| Hermes Agent | Loads and runs the skills | [Installation guide](https://hermes-agent.nousresearch.com/docs/getting-started/installation), then `hermes doctor` |
| Git | Clones and updates this repository | [Git downloads](https://git-scm.com/downloads), then `git --version` |
| Java JDK 17 or newer | Runs Clojure and the skills; JDK 17+ is also required by clojure-mcp | [OpenJDK](https://openjdk.org/), then `java -version` |
| Clojure CLI | Runs commands, downloads Maven and git dependencies, and starts test or nREPL aliases | [Clojure installation guide](https://clojure.org/guides/install_clojure), then `clojure --version` |

Maven and git library dependencies are declared in each skill's `deps.edn` and downloaded by the Clojure CLI. Relative `:local/root` skill dependencies are not downloaded; link or copy them at the paths described above.

Linux and macOS are supported by the Obsidian skills. Some process-control and Proton integrations are Linux-only, so always check the skill's own **Requirements** section before installing it.

## Clone the atelier 🧺

Start with one checkout, wherever you keep source code:

```bash
git clone https://github.com/hai-lollie/hermes-skills.git
cd hermes-skills || exit 1
export HERMES_SKILLS_REPO="$PWD"
```

The environment variable is only a convenience for the commands below. You can also replace `$HERMES_SKILLS_REPO` with the checkout's absolute path.

Now choose **one** discovery method. All three work, but they have different update and self-improvement behavior.

### Option 1: `skills.external_dirs`, easiest for the whole collection ✨

Tell Hermes to scan the checkout directly:

```bash
hermes config get skills.external_dirs
hermes config set skills.external_dirs "[\"$HERMES_SKILLS_REPO\"]"
```

If the first command shows existing entries, include them in the JSON array too; `config set` replaces the array rather than appending to it.

**Best for:** the simplest setup, immediate access to every published skill, and effortless `git pull` updates. New skills added to the repository are discovered without more links or copies.

**Things to know:** direct agent-managed edits can modify a writable external checkout. Repo-owned external skills are not the best place to accumulate private automatic improvements. Use real local copies for a self-improving sandbox. A local skill with the same name takes precedence over the external copy.

### Option 2: symlinks, easiest for a curated collection 🎀

Link only the skills you want, plus everything in their **Requires** column. Preserve the repository's relative paths:

```bash
mkdir -p ~/.hermes/skills/email
ln -s "$HERMES_SKILLS_REPO/email/email-reader" \
  ~/.hermes/skills/email/email-reader
```

**Best for:** selecting exactly which skills appear in Hermes while still receiving every upstream change through `git pull`.

**Things to know:** edits through the link change the Git checkout. Hermes resolves the real path, so a symlink to an external checkout has the same autonomous-maintenance limitations as `external_dirs`. Link every relative `:local/root` dependency at its matching path.

### Option 3: real copies, easiest for local customization 🌸

Copy each selected skill and its dependencies into Hermes's primary skills directory:

```bash
DEST="${HERMES_HOME:-$HOME/.hermes}/skills/email/email-reader"
mkdir -p "${DEST%/*}"
if [ -e "$DEST" ] || [ -L "$DEST" ]; then
  printf 'Destination exists; follow the migration steps below.\n' >&2
  exit 1
fi
cp -a "$HERMES_SKILLS_REPO/email/email-reader" "$DEST"
```

**Best for:** private customization and Hermes's self-improvement loop. Real local copies take precedence over external copies, and background improvements do not rewrite the public checkout. You can later review and publish selected improvements yourself.

**Things to know:** `git pull` does not update copies. Compare and recopy upstream changes manually, preserving your `config.local.edn` and intentional local improvements. Copy dependencies to the same relative paths as well. Never copy over an existing destination: it can nest the new copy inside an existing directory or follow a previous symlink. To migrate from a symlink, remove only the link with `rm "$DEST"` and rerun the guarded copy; the checkout and its configuration stay intact. For an existing real directory, rename it to a backup first, rerun the copy, then merge back its private configuration and intentional improvements.

### Installation choices at a glance

| Method | Upstream updates | Local self-improvement | Setup effort |
| --- | --- | --- | --- |
| `external_dirs` | Automatic after `git pull` and skill reload | Direct edits can touch the checkout; autonomous maintenance may skip repo-owned skills | Lowest, one config entry for everything |
| Symlinks | Automatic after `git pull` and skill reload | Same limitation after Hermes resolves the link target | Low, one link per selected skill and dependency |
| Real copies | Manual | Best isolated sandbox for local improvements | Medium, with manual update merging |

### Receive upstream updates 🔄

Review the changes, then fast-forward your checkout:

```bash
cd "$HERMES_SKILLS_REPO" || exit 1
git fetch --prune origin
git log --oneline HEAD..'@{upstream}'
git diff HEAD..'@{upstream}'
# Review the commits and diff before continuing.
git merge --ff-only '@{upstream}'
```

External-directory and symlink installs see the updates after Hermes reloads its skills. For real copies, compare the updated checkout with your local versions, then copy selected changes without overwriting private configuration or improvements you want to keep.

For a non-default Hermes profile, use its Hermes home for file paths and select that profile for Hermes CLI operations with the global `-p` option, for example `hermes -p <profile> config get skills.external_dirs`, `hermes -p <profile> config set ...`, and `hermes -p <profile> skills list`. Use the same selection for `hermes doctor` and MCP registration when configuring that profile. After installing or updating, restart Hermes or start a new session, then check `hermes skills list`.

> **Why not install these from the Skills Hub?** Hub installation copies supporting folders such as `references/`, `templates/`, `scripts/`, `assets/`, and `examples/`, but not the Clojure `src/` tree. Use one of the clone-based methods above for these skills.

## Add skill-specific ingredients 🎁

The table in [The skill shelf](#the-skill-shelf-) lists skill-to-skill dependencies. These external tools and services are separate:

| Skills | Extra requirements |
| --- | --- |
| Email Reader | [himalaya 3](https://github.com/pimalaya/himalaya) for `:himalaya` providers, with configured mail accounts. Linux `setsid` and `kill` provide full process-group cleanup. MCP and generic command providers are also supported. |
| Firecrawl Web | [Babashka](https://github.com/babashka/babashka), the [`sqlite3`](https://www.sqlite.org/download.html) command-line program (`sudo dnf install sqlite`, `sudo apt install sqlite3`, or `brew install sqlite`), and a Firecrawl API key. |
| Newsletter Unsubscribe, Package Tracker, Unanswered Email Follow-up | Email Reader with at least one configured provider. Babashka is needed for their integration fixture commands. Package Tracker can optionally use the Conduit plugin with Pulse. |
| NFe Archiver | Email Reader, Proton Drive Handler, `curl`, and a configured Proton Drive destination. Its attachment flow uses a himalaya provider. |
| Proton Pass, Shopping Protocol | [Proton Pass CLI 2.8+](https://protonpass.github.io/pass-cli/get-started/installation/), [`pass`](https://www.passwordstore.org/), a Proton Pass AI access token, and Chromium for browser fills. Linux `setsid` and `pgrep` are required. Shopping Protocol also needs Hermes's managed browser. |
| Proton Drive Handler | [Proton Drive CLI 0.9+](https://proton.me/support/drive-cli), `pass`, and Linux `setsid` and `pgrep`. Proton Pass and Hermes's managed browser are used only for the browser fallback. |
| Todoist Weekly Deadlines | [Babashka](https://github.com/babashka/babashka) and Todoist's official MCP server connected to Hermes. The card needs the Conduit plugin with Pulse turned on. |
| Obsidian, Obsidian Knowledge | A directory of Markdown notes. Their READMEs also show how to link optional command wrappers into `~/.local/bin`. |

### Optional: Firecrawl remote browsers 🌐

[Firecrawl](https://www.firecrawl.dev/referral?rid=WPZCA3Z5) (**referral link**) can provide a real remote browser for navigation, sign-ins, and checkouts. Create an API key, store it as `FIRECRAWL_API_KEY` in the active profile's `.env`, then select Hermes's bundled provider:

```bash
hermes config set browser.cloud_provider firecrawl
```

Ask Hermes to open a URL, read the page, and navigate in small steps with its browser tools. This provider choice applies to the whole profile. Remote sessions cost credits, and anything typed into a page, including passwords, one-time codes, and card data, is handled on Firecrawl's machines. Close sessions when the task ends.

Proton Pass can fill **login identifiers, passwords, one-time codes, and card security codes** in an allowed remote browser through its `fill` and `fill-card-code` commands. List the exact host from the session's `wss://` Chrome DevTools Protocol address in Proton Pass's private configuration:

```clojure
{:remote-browser {:hosts ["<exact-cdp-host>"]}}
```

Keep the full DevTools address out of chat and command arguments. Store it in an owner-only file and pass that file through `:remote-browser` as shown in the [Proton Pass remote-browser guide](security/proton-pass/README.md#remote-browsers). Never add a remote host you do not trust with those secrets.

For Proton Pass and Proton Drive on a headless Linux host, see their READMEs for token scope, credential storage, sign-in, and verification steps. Never paste access tokens, passwords, or one-time codes into chat.

## Configure without committing secrets 🔐

Read the selected skill's `README.md` and `SKILL.md`, then create its local configuration when provided:

Set `SKILL_DIR` to the **installed** skill directory and `CONFIG_TEMPLATE` to the template named in that skill's README. Email Reader uses `config.local.example.edn`; Obsidian uses `config.template.edn`. Create the local configuration only when it does not already exist:

```bash
# Options 1 and 2: the checkout is the installed skill.
SKILL_DIR="$HERMES_SKILLS_REPO/email/email-reader"
# Option 3: use this destination instead, within the active profile's Hermes home.
# SKILL_DIR="${HERMES_HOME:-$HOME/.hermes}/skills/email/email-reader"

CONFIG_TEMPLATE=config.local.example.edn
# For Obsidian, use this instead:
# CONFIG_TEMPLATE=config.template.edn

cd "$SKILL_DIR" || exit 1
if [ ! -e config.local.edn ] && [ ! -L config.local.edn ]; then
  cp "$CONFIG_TEMPLATE" config.local.edn
fi
chmod 600 config.local.edn
```

Real copies load configuration from their destination, not from the checkout. Never overwrite an existing `config.local.edn` during setup or updates.

`config.local.edn` is gitignored and deep-merged over the public defaults for skills that use this pattern. Keep credentials and personal values there, never in tracked files. Some skills also support symlinking that file to private configuration outside the checkout; follow the individual README.

Runtime state belongs outside version control too. Review each skill before running it, grant only the account access it needs, and preserve its approval and privacy boundaries ✨

## Development ingredients 🧰

You do not need these extras merely to invoke most skills. They make running fixtures, linting, and REPL-driven development much nicer.

### Babashka (`bb`)

[Babashka](https://github.com/babashka/babashka) is a fast-starting Clojure interpreter. The integration fixtures for Newsletter Unsubscribe, Package Tracker, and Unanswered Email Follow-up use it.

On Linux or macOS, the official quick installer is:

```bash
bash < <(curl -s https://raw.githubusercontent.com/babashka/babashka/master/install)
bb --version
```

With Homebrew on Linux or macOS:

```bash
brew install borkdude/brew/babashka
```

You can also download a binary from [Babashka releases](https://github.com/babashka/babashka/releases) and put it on `PATH`.

### clojure-mcp

[clojure-mcp](https://github.com/bhauman/clojure-mcp) gives Hermes a persistent Model Context Protocol connection to a Clojure nREPL. It is a development tool, not a runtime prerequisite for these skills.

Install it globally with the Clojure tools installer:

```bash
clojure -Ttools install-latest :lib io.github.bhauman/clojure-mcp :as mcp
```

Register Hermes's recommended REPL-only profile, replacing the example project path with the skill you want to develop:

```bash
hermes mcp add clojure-mcp -- \
  clojure -Tmcp start :config-profile :repl :fallback-nrepl true \
  :project-dir '"/absolute/path/to/hermes-skills/email/email-reader"'
hermes mcp test clojure-mcp
```

When prompted, enable the three REPL tools. `:fallback-nrepl true` starts a temporary nREPL when none is running. Each skill also has an `:nrepl` alias; for a test-classpath REPL, run `clojure -M:test:nrepl` from that skill directory instead. Use a different MCP server name and `:project-dir` when working on another skill. See the [clojure-mcp installation guide](https://github.com/bhauman/clojure-mcp#-installation) for profiles, fixed ports, and legacy structural editing tools.

### Test and lint tools

| Tool | Purpose | Setup |
| --- | --- | --- |
| [clj-kondo](https://github.com/clj-kondo/clj-kondo) | Static Clojure linting | Follow its installation guide, then `clj-kondo --version` |
| [clojure-lsp](https://clojure-lsp.io/installation/) | Semantic diagnostics and language-server features | Follow its installation guide, then `clojure-lsp --version` |
| [ripgrep](https://github.com/BurntSushi/ripgrep#installation) | Faster search in clojure-mcp's legacy full toolkit | Optional, install `rg` with your package manager |
| clj-mutate | Mutation testing | Declared by each skill's `:mutate` alias; see its `command.md` for the exact invocation |

Run the standard checks from an individual skill directory:

```bash
clojure -M:test
clj-kondo --lint src test
clojure-lsp diagnostics --raw --filenames src,test
```

Skill-specific development, nREPL, integration, and mutation commands live in each `command.md`.

Mutation runs use `scripts/mutation-suite.sh` as clj-mutate's test command. It is development tooling for this repository, not part of any installed skill. clj-mutate runs each mutant in a bare worker folder under `target/mutation-workers/`, where relative `:local/root` dependencies and files such as `tests.edn` or `config.edn` are missing; a failing classpath there counts as a killed mutant. The script gives the worker absolute local roots and links the skill's files before it runs `clojure -M:test`. Before trusting a score, run its self-check from the skill directory; it runs the unchanged suite in a worker-shaped folder and fails unless the suite passes:

```bash
bash "$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh" --check
```

## Contribute with care 💗

The published skills include tests and privacy guidance; most also include integration and architecture checks. See each skill's `command.md` for its actual checks. Keep private configuration, credentials, runtime mail, tracking state, and generated caches out of version control. Preserve every documented safety and approval guarantee, and run the skill's checks before opening a pull request.

Made with Clojure, careful tests, and a little alchemy~ 🌷
