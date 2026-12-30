"""Running `bb web`. The rules (credits, copies, excluded sites) are the skill's; this only passes words along."""

from __future__ import annotations

import json
import shutil
import subprocess
from pathlib import Path
from typing import Any, Callable

SKILL_DIR = Path(__file__).resolve().parent.parent
TIMEOUT_S = 110  # Hermes gives a page read 120 s


class Refusal(Exception):
    """What the skill printed instead of an answer, or why it printed nothing readable."""

    def __init__(self, reason: str, explanation: str, details: dict[str, Any] | None = None):
        self.reason, self.details = reason, details or {}
        told = ", ".join(f"{name}: {value}" for name, value in self.details.items())
        super().__init__(f"firecrawl-web refused ({reason}): {explanation}" + (f" {told}" if told else ""))


class WebCommand:
    """The skill's `bb web`, with JSON answers."""

    def __init__(self, skill_dir: Path | str = SKILL_DIR, run: Callable[..., Any] = subprocess.run,
                 which: Callable[[str], str | None] = shutil.which):
        self.config = Path(skill_dir) / "bb.edn"
        self.run, self.which = run, which

    def ready(self) -> bool:
        """Whether the programs and the skill are there; runs nothing."""
        return bool(self.which("bb") and self.which("sqlite3")) and self.config.is_file()

    def answer(self, command: str, via: str, options: list[str], subject: str) -> dict[str, Any]:
        """Run one command about a subject and return its outcome, or raise its refusal."""
        words = ["bb", "--config", str(self.config), "web", command, "--json", "--via", via, *options, "--", subject]
        try:
            done = self.run(words, capture_output=True, text=True, timeout=TIMEOUT_S, stdin=subprocess.DEVNULL)
        except subprocess.TimeoutExpired:
            raise Refusal("too-slow", f"`bb web {command}` did not finish within {TIMEOUT_S} s") from None
        except OSError as failure:
            raise Refusal("not-started", f"`bb web {command}` could not start: {failure.strerror}") from None
        try:
            outcome = json.loads(done.stdout if done.returncode == 0 else done.stderr)
        except ValueError:
            outcome = None
        if not isinstance(outcome, dict):
            raise Refusal("unreadable", f"`bb web {command}` gave an unreadable answer (exit status {done.returncode})")
        if done.returncode != 0:
            raise Refusal(str(outcome.pop("refused", "unknown")), str(outcome.pop("explanation", "")), outcome)
        return outcome
