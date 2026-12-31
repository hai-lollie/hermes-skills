"""Reading Todoist for `bb week`. The skill decides what to ask and what it means; this only carries data."""

from __future__ import annotations

import json
import shutil
import subprocess
from pathlib import Path
from typing import Any, Callable

SKILL_DIR = Path(__file__).resolve().parent.parent
TIMEOUT_S = 30
MOST_PAGES = 20
READING_TOOLS = {"user-info", "find-tasks", "find-tasks-by-date", "fetch-object"}


class Refusal(Exception):
    """Why the week could not be read or shown."""

    def __init__(self, reason: str, explanation: str, details: dict[str, Any] | None = None):
        self.reason = reason
        told = ", ".join(f"{name}: {value}" for name, value in (details or {}).items())
        super().__init__(f"todoist-weekly-deadlines refused ({reason}): {explanation}" + (f" {told}" if told else ""))


class Week:
    """The skill's `bb week`, fed with what Todoist's MCP server answers."""

    def __init__(self, skill_dir: Path | str = SKILL_DIR, run: Callable[..., Any] = subprocess.run,
                 which: Callable[[str], str | None] = shutil.which):
        self.config = Path(skill_dir) / "bb.edn"
        self.run, self.which = run, which

    def ready(self) -> bool:
        """Whether the program and the skill are there; runs nothing."""
        return bool(self.which("bb")) and self.config.is_file()

    def review(self, mcp: Any) -> dict[str, Any]:
        """This week's deadlines and the tasks to pick from."""
        return self._read(mcp, "review")

    def card(self, mcp: Any, focus: list[str]) -> dict[str, Any]:
        """The card with the picked focus, and its text."""
        return self._read(mcp, "card", f"--focus={','.join(focus)}")

    def _read(self, mcp: Any, *command: str) -> dict[str, Any]:
        """Ask Todoist what the skill wants to know, then run a command on all of it."""
        asked = self._answer({}, "account-query")
        server = str(asked["server"])
        account = _called(mcp, server, asked)
        tasks: list[Any] = []
        for query in self._answer({"account": account}, "queries")["calls"]:
            tasks += _every_page(mcp, server, query)
        outcome = self._answer({"account": account, "tasks": tasks}, *command)
        if "unread" in outcome:
            tasks += [_called(mcp, server, query).get("object") for query in outcome["unread"]]
            outcome = self._answer({"account": account, "tasks": tasks}, *command)
        if "unread" in outcome:
            raise Refusal("unread-tasks", "Todoist kept cutting a description that may hold a deadline")
        return outcome

    def _answer(self, given: dict[str, Any], *command: str) -> dict[str, Any]:
        """Run one command and return its answer, or raise its refusal."""
        words = ["bb", "--config", str(self.config), "week", *command]
        try:
            done = self.run(words, input=json.dumps(given), capture_output=True, text=True, encoding="utf-8",
                            timeout=TIMEOUT_S)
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


def _called(mcp: Any, server: str, query: dict[str, Any]) -> dict[str, Any]:
    """What one of Todoist's reading tools answers. The grant Hermes gives covers the whole server, so any other
    tool is refused here."""
    tool = query["tool"]
    if tool not in READING_TOOLS:
        raise Refusal("not-a-reading-tool", f"{tool} is never called by this plugin")
    try:
        answer = mcp.call(server, tool, query["arguments"])
    except PermissionError as failure:
        raise Refusal("not-allowed", str(failure)) from None
    if not answer.ok:
        raise Refusal("todoist-failed", f"{tool}: {answer.error}")
    for found in (answer.result, answer.structured):
        read = found if isinstance(found, dict) else _object(found)
        if read is not None:
            return read
    raise Refusal("unreadable", f"Todoist's answer to {tool} is not a JSON object")


def _every_page(mcp: Any, server: str, query: dict[str, Any]) -> list[Any]:
    """The tasks of every page of an answer; part of them is never taken for all."""
    tasks: list[Any] = []
    arguments = dict(query["arguments"])
    for _ in range(MOST_PAGES):
        page = _called(mcp, server, {"tool": query["tool"], "arguments": arguments})
        if not isinstance(page.get("tasks"), list):
            raise Refusal("unreadable", f"Todoist's answer to {query['tool']} holds no tasks")
        tasks += page["tasks"]
        if not page.get("hasMore"):
            return tasks
        if not page.get("nextCursor"):
            break
        arguments = {**arguments, "cursor": page["nextCursor"]}
    raise Refusal("incomplete", f"Todoist did not give every task that {query['tool']} finds")
