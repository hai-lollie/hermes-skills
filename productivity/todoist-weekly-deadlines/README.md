# Todoist Weekly Deadlines for Hermes Agent 🗓️🎀

**Today's top 3 Todoist tasks, and right after them every deadline that ends this week**, on one card of the Pulse screen in Conduit ([plugin](https://github.com/kaishi00/hermes-conduit-notifier)). Strategies you choose pick the top 3 ✨

| Group | Task | Deadline |
| --- | --- | --- |
| Top 1 | Water the ferns | Tue 12 Jan |
| Top 2 | Return the library book | Overdue 7 Dec 2026 |
| Top 3 | Sort the seed box | No date |
| This week | Send the form | Sat 2 Jan |

## What it does

- **Picks the top tasks** with nine strategies that take turns, in your order
- **Finds deadlines** wherever your Todoist plan keeps them
- **Keeps one card**: a refresh moves it to the top instead of adding another
- **Falls back to the Inbox** when Pulse cannot take the card
- **Gives the same list as text**, for a morning brief
- **Only reads Todoist.** It never completes, changes or creates a task

## Strategies

Each strategy adds its best task that is not on the card yet. Then the next one has its turn, and they start again until there are enough. So the first ones in your list decide most.

| Strategy | Picks |
| --- | --- |
| `nearest-deadline` | The next deadline within `:days-ahead` days |
| `due-today-and-tomorrow` | What ends today or tomorrow |
| `priority-and-overdue` | Overdue tasks by priority, among equals the most recent first |
| `oldest-overdue` | Overdue tasks, the longest overdue first |
| `related-to-last-done` | Tasks that share a parent, section, project or label with the current task, or else with the last one finished |
| `quick-win` | Short tasks, by their duration or a label, the important ones first |
| `next-step` | The first open step of each numbered series, such as `Study 01: …` or `02 Read …` |
| `quiet-area` | Tasks from the section or project where nothing was finished for the longest time |
| `random` | A draw that holds for the whole day |

`nearest-deadline` and `due-today-and-tomorrow` use a task's deadline, or its due date when it has none. Todoist lists finished tasks of the last 90 days without repeating ones, so finishing a daily routine does not count for `related-to-last-done` and `quiet-area`.

A chat or a scheduled job can ask for other strategies, fewer tasks, or name the task at hand, for one run. It cannot choose where the result goes or what Todoist is asked.

## Free, Pro and Business

Todoist has a deadline field on [Pro and Business only](https://todoist.com/help/todoist/features/introduction-to-deadlines-in-todoist-uMqbSLM6U). The command reads your plan from the account and looks in the right place:

- **Free:** write the deadline in the task description, as a line such as `Deadline: 2030-01-31`. The text before the date is `:deadline-marker`.
- **Pro and Business:** use the deadline field. A line in the description still counts for a task without one, so tasks from before an upgrade keep working.

A task with neither goes by its due date. The Pro and Business path follows Todoist's documentation and is covered by tests with made-up answers; it has not been tried with a paid account.

## Requirements

- [Hermes Agent](https://hermes-agent.nousresearch.com/docs/) on Linux or macOS, with the official Todoist MCP server connected (`https://ai.todoist.net/mcp`)
- [Babashka](https://github.com/babashka/babashka#installation) (`bb`)
- For delivery: the Conduit plugin. Without it the tools still answer with the text
- For the tests: a Java JDK and the Clojure CLI

## Install

Make the skill visible to Hermes as described in the [repository README](../../README.md). Then go to **the copy that Hermes uses** (your checkout, or your own copy under `~/.hermes/skills`) and turn on its plugin:

```bash
cd productivity/todoist-weekly-deadlines
HOME_DIR="${HERMES_HOME:-$HOME/.hermes}"
mkdir -p "$HOME_DIR/plugins"
ln -s "$PWD/hermes-plugin" "$HOME_DIR/plugins/todoist-weekly-deadlines"
hermes plugins enable todoist-weekly-deadlines
hermes config set plugins.entries.todoist-weekly-deadlines.mcp_allowlist '["todoist"]'
bb --config "$PWD/bb.edn" week check-config
```

The `mcp_allowlist` lets the plugin use Hermes' own Todoist connection, so no token is stored anywhere else. When your server has another name, use it here and in `:todoist :server`. Hermes gives that permission for a whole server, including tools that change tasks. This plugin calls four reading tools only (`user-info`, `find-tasks`, `find-completed-tasks`, `fetch-object`) and refuses any other.

For the card, turn on Pulse in Conduit. For the Inbox, add a feed named `Todoist` in Conduit's Inbox and let Hermes file reports in it.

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
| `:excluded-projects` | `[]` | Nor do tasks of the projects with these ids. A project's id is the last part of its address in the Todoist web app |
| `:deadline-marker` | `"Deadline:"` | The text right before a date in a description. Letter case does not matter; the last one in a description counts |
| `:todoist :server` | `"todoist"` | Name of the Todoist MCP server in Hermes |
| `:top :max` | `3` | Number of top tasks, 1 to 10 |
| `:top :strategies` | all nine | Which strategies pick, in which order |
| `:top :days-ahead` | `14` | How far `nearest-deadline` looks, 0 to 90 days |
| `:quick-win :most-minutes` | `30` | Longest task that is a quick win, 1 to 480 |
| `:quick-win :labels` | `["quick-win"]` | Labels that make a task a quick win |
| `:card :title` | `"Todoist this week"` | Heading of the card, up to 80 characters |
| `:inbox :feed` | `"Todoist"` | Conduit feed for the text when Pulse cannot take the card |
| `:skill-steer` | `${HERMES_HOME}/local/todoist-weekly-deadlines/skill-steer.md` | Your private notes for the agent |

The marker also matches inside longer text: `Deadline:` finds `Hard deadline: 2030-01-31` too. Dates are written `YYYY-MM-DD`. One that cannot be read is reported and never guessed; the due date is used instead.

`skill-steer.md` is a plain Markdown file outside the repository, for notes such as "quick wins on weekends".

## Limits worth knowing

- "This week" runs from today to `:week-ends-on`. An open deadline from before today is overdue: `priority-and-overdue` and `oldest-overdue` find it, and the week's list does not hold it.
- The card and the Inbox report are written through Conduit's own Python code, because Conduit has no command for a drawn card. A Conduit update can change that code; the plugin then says `conduit-changed`.
- When Pulse took a card but it cannot be read back as written, the text goes to the Inbox as well. Twice is better than not at all.
- `next-step` needs one clear number in a series: `01 …`, `1. …` or `Study 2: …`. "3 lemons" and "2 bottles" alone are no steps.
- A card you marked as done or put away stays away, and the next run adds a new one. A card you put off with "Not now" is refreshed without coming back early.
- The table holds 50 rows. A fuller week ends with a row that counts the rest; the text always has all of them. Conduit's Inbox takes about 65,000 characters, some 600 deadlines; a longer text is refused, never cut.
- All open tasks assigned to you or to nobody are read, up to 5,000. When Todoist gives less than it has, the plugin refuses instead of showing part of a week.

## Privacy

Tasks go from Hermes' Todoist connection to the local command and to Conduit on your machine. Nothing is saved in between. The plugin also reads your account's plan and time zone; the name and email in the same answer are not used.
