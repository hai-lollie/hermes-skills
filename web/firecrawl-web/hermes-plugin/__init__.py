"""Hermes web search, page reading and `web_ask`, all done by the firecrawl-web skill's `bb web`."""

from hermes_sdk import Plugin, ToolCall

from .ask import answers
from .command import WebCommand
from .provider import FirecrawlWebProvider

_command = WebCommand()

plugin = Plugin()
plugin.provider(FirecrawlWebProvider(_command))


@plugin.tool(toolset="web", available=_command.ready, emoji="🔎",
             summary="Read only the passages of web pages that answer a question; far shorter than web_extract")
def web_ask(ctx: ToolCall, urls: list[str], question: str) -> str:
    """Return only the passages of one to five web pages that answer a question, about 500 tokens a page.
    Prefer it to web_extract when you look for something specific. Passages are matched by keyword, so ask in
    the language of the page, with words it is likely to use. The answer names words that were not found.
    A page that was saved a short while ago, or a saved manual, is searched again at no cost."""
    return answers(_command, urls, question)
