# Todoist Weekly Deadlines command reference

This file contains exact shell invocations. It is documentation, not an auto-registered command file.

Run from the skill directory, or give the full path of its `bb.edn`. The Hermes plugin runs these commands for you.

```bash
bb --config "$PWD/bb.edn" week help
bb --config "$PWD/bb.edn" week check-config
bb --config "$PWD/bb.edn" week account-query
```

Answers are JSON on standard output. A refusal is JSON on standard error with exit status 1; it holds `refused` (the reason), `explanation` and details.

## From Todoist to a card

`account-query` and `queries` print the questions for Todoist's MCP server, each with its `tool` and `arguments`. Ask each one, following `nextCursor` while `hasMore` is true, and give all tasks to `review` or `card`.

```bash
echo '{"account": {"plan": "Todoist Free", "timezone": "Europe/Lisbon"}}' |
  bb --config "$PWD/bb.edn" week queries

cat > "${TMPDIR:-/tmp}/week.json" <<'JSON'
{"account": {"plan": "Todoist Free", "timezone": "Europe/Lisbon"},
 "tasks": [{"id": "a1", "content": "Send the form", "priority": "p1", "labels": [],
            "description": "Deadline: 2030-01-31"}]}
JSON
bb --config "$PWD/bb.edn" week review < "${TMPDIR:-/tmp}/week.json"
bb --config "$PWD/bb.edn" week card --focus=a1 < "${TMPDIR:-/tmp}/week.json"
```

When Todoist cut a description that may hold a deadline, `review` and `card` answer `unread` with the questions that fetch those tasks whole. Add each answer's `object` to `tasks` and run the command again.

`card` prints the card and its text. It does not write to Pulse; the plugin's `todoist_week_card` does.

## Development

```bash
clojure -M:test
clj-kondo --lint src test
bash hermes-plugin/run-tests.sh
clojure -M:test:nrepl
```

The plugin tests need the Python that runs Hermes; `run-tests.sh` looks for it, or set `HERMES_PYTHON`. Those that write a card use the installed Conduit plugin with an empty Pulse of their own, and are skipped without it.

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
