"""Reading Todoist for `bb week`. The skill decides what to ask and what it means; this only carries data."""

from __future__ import annotations

import json
import os
import shutil
import subprocess
from pathlib import Path
from typing import Any, Callable

SKILL_DIR = Path(__file__).resolve().parent.parent
TIMEOUT_S = 30
MOST_PAGES = 50
READING_TOOLS = {"user-info", "find-tasks", "find-completed-tasks", "fetch-object"}


class Refusal(Exception):
    """Why the week could not be read or delivered."""

    def __init__(self, reason: str, explanation: str, details: dict[str, Any] | None = None):
        self.reason, self.explanation, self.details = reason, explanation, details or {}
        super().__init__(f"{reason}: {explanation}")

    def told(self) -> dict[str, Any]:
        """The refusal as data."""
        return {"refused": self.reason, "explanation": self.explanation, **self.details}


class Week:
    """The skill's `bb week`, fed with what Todoist's MCP server answers."""

    def __init__(self, skill_dir: Path | str = SKILL_DIR, run: Callable[..., Any] = subprocess.run,
                 which: Callable[[str], str | None] = shutil.which):
        self.config = Path(skill_dir) / "bb.edn"
        self.run, self.which = run, which

    def ready(self) -> bool:
        """Whether the program and the skill are there; runs nothing."""
        return bool(self.which("bb")) and self.config.is_file()

    def read(self, mcp: Any, home: Path, strategies: list[str] | None = None, max_top: int | None = None,
             current_task: str | None = None) -> dict[str, Any]:
        """Ask Todoist what the skill wants to know, then let it choose."""
        choices = [f"--{name}={value}" for name, value in
                   [("strategies", None if strategies is None else ",".join(strategies)), ("max", max_top),
                    ("current", current_task)] if value is not None]

        def answer(given: dict[str, Any], *command: str) -> dict[str, Any]:
            return self._answer(home, given, *command)

        asked = answer({}, "account-query")
        server = str(asked["server"])
        account = _called(mcp, server, asked, "plan")
        questions = answer({"account": account}, "queries", *choices)
        found = {"account": account, "today": questions["today"], "tasks": [], "finished": []}
        for query in questions["calls"]:
            found[query["into"]] += _every_page(mcp, server, query)
        outcome = answer(found, "card", *choices)
        if "unread" in outcome:
            found["tasks"] += [_called(mcp, server, query, "object")["object"] for query in outcome["unread"]]
            outcome = answer(found, "card", *choices)
        if "unread" in outcome:
            raise Refusal("unread-tasks", "Todoist kept cutting a description that may hold a deadline")
        return outcome

    def _answer(self, home: Path, given: dict[str, Any], *command: str) -> dict[str, Any]:
        """Run one command for a profile and return its answer, or raise its refusal."""
        words = ["bb", "--config", str(self.config), "week", *command]
        try:
            done = self.run(words, input=json.dumps(given), capture_output=True, text=True, encoding="utf-8",
                            timeout=TIMEOUT_S, env={**os.environ, "HERMES_HOME": str(home)})
        except subprocess.TimeoutExpired:
            raise Refusal("too-slow", f"`bb week {command[0]}` did not finish within {TIMEOUT_S} s") from None
        except OSError as failure:
            raise Refusal("not-started", f"`bb week {command[0]}` could not start: {failure.strerror}") from None
        outcome = _object(done.stdout if done.returncode == 0 else done.stderr)
        if outcome is None:
            raise Refusal("unreadable", f"`bb week {command[0]}` gave an unreadable answer (exit {done.returncode})")
        if done.returncode != 0:
            raise Refusal(str(outcome.pop("refused", "unknown")), str(outcome.pop("explanation", "")), outcome)
        return outcome


def _object(text: Any) -> dict[str, Any] | None:
    """The JSON object in a text, or None."""
    try:
        found = json.loads(text)
    except (TypeError, ValueError):
        return None
    return found if isinstance(found, dict) else None


def _called(mcp: Any, server: str, query: dict[str, Any], expected: str) -> dict[str, Any]:
    """What one of Todoist's reading tools answers: an object with the expected key. The grant Hermes gives covers
    the whole server, so any other tool is refused here."""
    tool = query["tool"]
    if tool not in READING_TOOLS:
        raise Refusal("not-a-reading-tool", f"{tool} is never called by this plugin")
    try:
        answer = mcp.call(server, tool, query["arguments"])
    except PermissionError as failure:
        raise Refusal("not-allowed", str(failure)) from None
    if not answer.ok:
        raise Refusal("todoist-failed", f"Todoist could not answer {tool}", {"todoist": str(answer.error)})
    if answer.truncated:
        raise Refusal("incomplete", f"Todoist's answer to {tool} was cut")
    for found in (answer.structured, answer.result):
        read = found if isinstance(found, dict) else _object(found)
        if read is not None and expected in read:
            return read
    raise Refusal("unreadable", f"Todoist's answer to {tool} holds no {expected}")


def _every_page(mcp: Any, server: str, query: dict[str, Any]) -> list[Any]:
    """The tasks of every page of an answer; part of them is never taken for all."""
    tasks: list[Any] = []
    arguments = dict(query["arguments"])
    for _ in range(MOST_PAGES):
        page = _called(mcp, server, {"tool": query["tool"], "arguments": arguments}, "tasks")
        cursor, more = page.get("nextCursor"), page.get("hasMore")
        if not isinstance(page["tasks"], list) or more not in (True, False) or bool(cursor) != more:
            break
        tasks += page["tasks"]
        if not more:
            return tasks
        arguments = {**arguments, "cursor": cursor}
    raise Refusal("incomplete", f"Todoist did not give every task that {query['tool']} finds")
