# Todoist Weekly Deadlines command reference

This file contains exact shell invocations. It is documentation, not an auto-registered command file.

Run from the skill directory, or give the full path of its `bb.edn`. The Hermes plugin runs these commands for you.

```bash
bb --config "$PWD/bb.edn" week help
bb --config "$PWD/bb.edn" week check-config
bb --config "$PWD/bb.edn" week strategies
bb --config "$PWD/bb.edn" week account-query
```

Except for `help`, answers are JSON on standard output. A refusal is JSON on standard error with exit status 1; it holds `refused` (the reason), `explanation` and details.

## From Todoist to a card

`account-query` and `queries` print the questions for Todoist's MCP server, each with its `tool` and `arguments`. Ask each one, following `nextCursor` while `hasMore` is true, and put the tasks under the key that `into` names.

```bash
echo '{"account": {"plan": "Todoist Free", "timezone": "Europe/Lisbon"}}' |
  bb --config "$PWD/bb.edn" week queries

TODAY="$(TZ=Europe/Lisbon date +%F)"
echo '{"account": {"plan": "Todoist Free", "timezone": "Europe/Lisbon"},
       "today": "'"$TODAY"'",
       "finished": [],
       "tasks": [{"id": "a1", "content": "Send the form", "priority": "p1", "labels": [],
                  "description": "Deadline: '"$TODAY"'"}]}' |
  bb --config "$PWD/bb.edn" week card --strategies=nearest-deadline,random --max=1
```

| Option of `queries` and `card` | Meaning |
| --- | --- |
| `--strategies=NAME,NAME` | Other strategies for this run, in this order. Give both commands the same |
| `--max=NUMBER` | Fewer top tasks than `:top :max` |
| `--current=WORDS` | The task at hand, by id or title, for `related-to-last-done` |

`today` comes from the answer of `queries`. When it is another day by the time `card` runs, the command refuses with `day-changed`, because the tasks may not cover the new week.

When Todoist cut a description that may hold a deadline, `card` answers `unread` with the questions that fetch those tasks whole. Add each answer's `object` to `tasks` and run the command again.

`card` prints the card, its text and the Inbox report. It delivers nothing; the plugin's `todoist_week_deliver` does.

## Development

```bash
clojure -M:test
clj-kondo --lint src test
bash hermes-plugin/run-tests.sh
clojure -M:test:nrepl
```

The plugin tests need the Python that runs Hermes; `run-tests.sh` looks for it, or set `HERMES_PYTHON`. Those that deliver use the installed Conduit plugin with an empty Pulse and Inbox of their own, and are skipped without it.

Mutation tests go through the repository's `scripts/mutation-suite.sh`. Trust a score only after its `--check` passes:

```bash
H="$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh"
bash "$H" --check && {
  clojure -M:mutate src/todoist_weekly_deadlines/logic/task.clj --mutate-all \
    --test-command "bash $H unit" --test-roots test/unit,test/integration --no-coverage --max-workers 4
  clojure -M:mutate src/todoist_weekly_deadlines/plugin/cli.clj --mutate-all \
    --test-command "bash $H integration" --test-roots test/unit,test/integration --no-coverage --max-workers 4
}
```
