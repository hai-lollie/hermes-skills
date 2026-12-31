# Todoist Weekly Deadlines for Hermes Agent 🗓️🎀

One card on the Pulse screen of Conduit ([plugin](https://github.com/kaishi00/hermes-conduit-notifier)) with **up to three focus tasks** and **every Todoist deadline that ends this week**. Your agent picks the focus, tested commands do the rest ✨

| Group | Task | Deadline |
| --- | --- | --- |
| Focus 1 | Water the ferns | Tue 12 Jan |
| Focus 2 | Return the library book | Overdue 7 Dec 2026 |
| This week | Send the form | Sat 2 Jan |

## What it does

- **Finds deadlines** wherever your Todoist plan keeps them
- **Offers the most pressing tasks**, so that the agent picks from facts instead of memory
- **Keeps one card**: a refresh moves it to the top instead of adding another
- **Gives the same list as text**, for a morning brief
- **Only reads Todoist.** It never completes, changes or creates a task

## Free, Pro and Business

Todoist has a deadline field on [Pro and Business only](https://todoist.com/help/todoist/features/introduction-to-deadlines-in-todoist-uMqbSLM6U). The command reads your plan from the account and looks in the right place:

- **Free:** write the deadline in the task description, as a line such as `Deadline: 2030-01-31`. The text before the date is `:deadline-marker`.
- **Pro and Business:** use the deadline field. A line in the description still counts for a task without one, so tasks from before an upgrade keep working.

A task with neither goes by its due date. The Pro and Business path follows Todoist's documentation and is covered by tests with made-up answers; it has not been tried with a paid account.

## Requirements

- [Hermes Agent](https://hermes-agent.nousresearch.com/docs/) with the official Todoist MCP server connected (`https://ai.todoist.net/mcp`)
- [Babashka](https://github.com/babashka/babashka#installation) (`bb`)
- For the card: the Conduit plugin, with Pulse turned on. Without it you still get the text
- For the tests: a Java JDK and the Clojure CLI

## Install

Make the skill visible to Hermes as described in the [repository README](../../README.md), then turn on its plugin:

```bash
cd productivity/todoist-weekly-deadlines
HOME_DIR="${HERMES_HOME:-$HOME/.hermes}"
mkdir -p "$HOME_DIR/plugins"
ln -s "$PWD/hermes-plugin" "$HOME_DIR/plugins/todoist-weekly-deadlines"
hermes plugins enable todoist-weekly-deadlines
hermes config set plugins.entries.todoist-weekly-deadlines.mcp_allowlist '["todoist"]'
bb --config "$PWD/bb.edn" week check-config
```

The last setting lets the plugin use Hermes' own Todoist connection, so no token is stored anywhere else. Hermes gives that permission for a whole server, including tools that change tasks. This plugin calls four reading tools only (`user-info`, `find-tasks`, `find-tasks-by-date`, `fetch-object`) and refuses any other.

Start a new chat afterwards and ask for your Todoist week.

**Way back:** `hermes plugins disable todoist-weekly-deadlines`, then remove the link.

## Settings

Everything has a default. To change something, copy the example and keep only what you need:

```bash
if [ ! -e config.local.edn ] && [ ! -L config.local.edn ]; then
  cp config.local.example.edn config.local.edn
fi
chmod 600 config.local.edn
```

`config.local.edn` is ignored by git and laid over [config.edn](config.edn). A list you set replaces the default list.

| Setting | Default | Meaning |
| --- | --- | --- |
| `:timezone` | your Todoist account's | Decides which day is today |
| `:week-ends-on` | `:sunday` | Last day of the week, `:monday` to `:sunday` |
| `:excluded-labels` | `[]` | Tasks with one of these labels never appear, not even with a deadline |
| `:deadline-marker` | `"Deadline:"` | The text right before a date in a description. Letter case does not matter; the last one in a description counts |
| `:todoist :server` | `"todoist"` | Name of the Todoist MCP server in Hermes |
| `:todoist :filters` | `["p1"]` | [Todoist filters](https://todoist.com/help/articles/introduction-to-filters-V98wIH) for more tasks to pick from, beside overdue ones and those of the days ahead |
| `:focus :max` | `3` | Most focus tasks, 1 to 10 |
| `:focus :days-ahead` | `14` | How far ahead to look for tasks to pick from, 0 to 29 |
| `:focus :most-offered` | `40` | Most tasks shown to the agent, 1 to 200 |
| `:card :title` | `"Todoist focus"` | Heading of the card |
| `:skill-steer` | `${HERMES_HOME}/local/todoist-weekly-deadlines/skill-steer.md` | Your private notes on how to pick the focus |

The marker also matches inside longer text: `Deadline:` finds `Hard deadline: 2030-01-31` too. Dates are written `YYYY-MM-DD`. One that cannot be read is reported and never guessed; the due date is used instead.

`skill-steer.md` is a plain Markdown file outside the repository, for rules such as "studying never comes before paperwork".

## Limits worth knowing

- The card is written through Conduit's own Python code, because Conduit has no command for it. A Conduit update can change that code; the plugin then says `conduit-changed` and writes nothing else.
- A card you marked as done or put away stays away. The next run adds a new one.
- The table holds 50 rows. A fuller week ends with a row that counts the rest.
- Every page of every answer is read, up to 2,000 tasks per question. When Todoist gives less than it has, the plugin refuses instead of showing part of a week.

## Privacy

Tasks go from Hermes' Todoist connection to the local command and to the local Pulse database. Nothing is saved in between. The plugin also reads your account's plan and time zone; the name and email in the same answer are not used.
