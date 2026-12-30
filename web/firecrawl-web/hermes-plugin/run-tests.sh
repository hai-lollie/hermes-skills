#!/usr/bin/env bash
# Run the plugin's tests with the Python that runs Hermes, so the real hermes_sdk base class is used.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
agent=${HERMES_AGENT_DIR:-$HOME/.hermes/hermes-agent}
python=${HERMES_PYTHON:-}
if [ -z "$python" ]; then
  for candidate in "$HOME"/.hermes/installs/*/environments/*/venv/bin/python; do
    if PYTHONPATH="$agent" "$candidate" -c 'import hermes_sdk.providers' 2>/dev/null; then python=$candidate; break; fi
  done
fi
[ -n "$python" ] || { echo "No Python that imports hermes_sdk; set HERMES_PYTHON" >&2; exit 2; }
cd "$here"
PYTHONPATH="$agent" PYTHONDONTWRITEBYTECODE=1 exec "$python" -m unittest discover -s tests "$@"
