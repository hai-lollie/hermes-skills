#!/usr/bin/env bash
# mutation-suite.sh - clj-mutate test command for the skills in this repository.
#
# Developer tooling only: no installed skill uses or ships this script.
#
# clj-mutate runs every mutant in <skill>/target/mutation-workers/<run>/worker-N.
# That worker holds a copy of deps.edn (and bb.edn), links to the test roots and
# a source overlay, nothing else. A relative :local/root such as
# "../../security/proton-pass" then resolves under target/ and the classpath
# fails, and tests that read tests.edn, config.edn, README.md, references/ or
# test/fixtures fail too. clj-mutate counts every such failure as KILLED, so the
# score reads 100% while no test ran. This script makes the worker look like the
# skill before it runs the suite:
#
#   - rewrites each relative :local/root in the worker's deps.edn and bb.edn to
#     an absolute path resolved against the skill directory (EDN read and
#     written with Babashka);
#   - links every file and folder of the skill that the worker lacks, at any
#     level of the worker's real directories (tests.edn, config.edn, README.md,
#     references/, test/fixtures, ...), except target/, .cpcache/ and
#     .nrepl-port;
#   - keeps personal files out of the worker: no *.local.* file at any depth
#     (*.local.example.* templates stay) is reachable from it. A linked folder
#     that holds one, including the test roots and source siblings clj-mutate
#     links, becomes a real folder whose other entries are linked one by one;
#   - runs `clojure -M:test` with this script's arguments.
#
# Outside a worker it only runs `clojure -M:test "$@"` and changes nothing.
# Repeated runs in the same worker are idempotent.
#
# Usage, from a skill directory (the shell expands the path before clj-mutate
# sees it, which splits the command on whitespace):
#
#   clojure -M:mutate src/<ns>.clj --mutate-all \
#     --test-command "bash $(git rev-parse --show-toplevel)/scripts/mutation-suite.sh" \
#     --test-roots test/unit,test/integration --no-coverage --max-workers 2
#
# Arguments after the script name go to the kaocha runner
# ("bash .../mutation-suite.sh unit integration").
#
# Self-check, run before trusting any score:
#
#   bash "$(git rev-parse --show-toplevel)/scripts/mutation-suite.sh" --check \
#     [--test-roots test/unit,test/integration] [kaocha args...]
#
# It builds target/mutation-workers/check.XXXXXX/worker-0 (a fresh folder per
# run, so parallel checks don't collide) with the layout clj-mutate makes
# (config copies, linked test roots, a source overlay), runs the unchanged suite
# there through this script, prints the test summary, deletes its own folder
# and exits non-zero unless the suite passes. --test-roots defaults to the
# existing :extra-paths of the :test alias.

set -euo pipefail

me="$(readlink -f "${BASH_SOURCE[0]}")"

die() {
  printf 'mutation-suite: %s\n' "$*" >&2
  exit 2
}

# Babashka program: rewrite relative :local/root entries of one EDN file to
# absolute paths under the skill directory. Writes only when something changed.
read -r -d '' absolute_roots_bb <<'CLJ' || true
(let [[skill-dir path] *command-line-args*
      file (clojure.java.io/file path)
      config (clojure.edn/read-string (slurp file))
      absolute (fn [root]
                 (let [target (clojure.java.io/file skill-dir root)]
                   (when-not (.isDirectory target)
                     (binding [*out* *err*]
                       (println "mutation-suite: local root" root "not found from" skill-dir))
                     (System/exit 2))
                   (.getCanonicalPath target)))
      rewritten (clojure.walk/postwalk
                  (fn [form]
                    (let [root (when (map? form) (:local/root form))]
                      (if (and (string? root)
                               (not (.isAbsolute (clojure.java.io/file root))))
                        (assoc form :local/root (absolute root))
                        form)))
                  config)]
  (when (not= config rewritten)
    (let [tmp (clojure.java.io/file (str path ".mutation-suite.tmp"))]
      (spit tmp (binding [*print-namespace-maps* false]
                  (with-out-str (clojure.pprint/pprint rewritten))))
      (java.nio.file.Files/move
        (.toPath tmp) (.toPath file)
        (into-array java.nio.file.CopyOption
                    [java.nio.file.StandardCopyOption/REPLACE_EXISTING
                     java.nio.file.StandardCopyOption/ATOMIC_MOVE]))))
  nil)
CLJ

# True when file name $1 is personal: *.local.* except *.local.example.*.
private_name() {
  case "$1" in
    *.local.example.*) return 1 ;;
    *.local.*) return 0 ;;
  esac
  return 1
}

# True when directory $1 holds a personal file at any depth, links followed.
holds_private() {
  [ -n "$(find -L "$1" -name '*.local.*' ! -name '*.local.example.*' -print -quit 2> /dev/null)" ]
}

# Make $1 reachable at $2 without its personal files: skip a personal file,
# link anything else, but turn a directory holding one into a real directory
# whose entries are linked the same way.
link_public() {
  local from="$1" to="$2" entry
  private_name "${from##*/}" && return 0
  if [ -d "$from" ] && holds_private "$from"; then
    mkdir -p "$to"
    for entry in "$from"/* "$from"/.[!.]* "$from"/..?*; do
      [ -e "$entry" ] || [ -L "$entry" ] || continue
      link_public "$entry" "$to/${entry##*/}"
    done
  else
    ln -s "$from" "$to"
  fi
}

# Remove personal files from the links already in worker $1 (clj-mutate links
# its test roots and source siblings whole): drop a link to a personal file and
# replace a directory link holding one with link_public's filtered copy.
seal_worker() {
  local worker="$1" link target
  while IFS= read -r -d '' link; do
    if private_name "${link##*/}"; then
      rm -f -- "$link"
    elif [ -d "$link" ] && holds_private "$link"; then
      target="$(readlink -f "$link")"
      rm -f -- "$link"
      link_public "$target" "$link"
    fi
  done < <(find "$worker" -type l -print0)
}

# Link each entry of skill dir $1 missing from worker dir $2; recurse into the
# worker's real (non-link) directories, which clj-mutate builds partially.
mirror_missing() {
  local from="$1" into="$2" top="$3" entry name
  for entry in "$from"/* "$from"/.[!.]* "$from"/..?*; do
    [ -e "$entry" ] || [ -L "$entry" ] || continue
    name="${entry##*/}"
    if [ "$top" = top ]; then
      case "$name" in
        target | .cpcache | .nrepl-port) continue ;;
      esac
    fi
    if [ ! -e "$into/$name" ] && [ ! -L "$into/$name" ]; then
      link_public "$entry" "$into/$name"
    elif [ -d "$into/$name" ] && [ ! -L "$into/$name" ] && [ -d "$entry" ]; then
      mirror_missing "$entry" "$into/$name" nested
    fi
  done
}

# Prepare clj-mutate worker $1 for the skill in $2.
prepare_worker() {
  local worker="$1" skill="$2" config link resolved found=no
  [ -f "$skill/deps.edn" ] || die "no deps.edn in skill directory $skill"
  # The linked test roots must point into the skill; otherwise this is not the
  # worker layout this script models.
  while IFS= read -r -d '' link; do
    resolved="$(readlink -f "$link" || true)"
    case "$resolved" in
      "$skill"/*) found=yes ;;
    esac
  done < <(find "$worker" -maxdepth 3 -type l -not -path "$worker/src/*" -print0)
  [ "$found" = yes ] || die "worker $worker has no test root linked into $skill"
  command -v bb > /dev/null || die "Babashka (bb) is required to rewrite local roots"
  for config in deps.edn bb.edn; do
    if [ -f "$worker/$config" ]; then
      bb -e "$absolute_roots_bb" "$skill" "$worker/$config" ||
        die "could not rewrite local roots in $worker/$config"
    fi
  done
  seal_worker "$worker"
  mirror_missing "$skill" "$worker" top
}

# Print the skill directory when the physical cwd is a clj-mutate worker.
worker_skill_dir() {
  local here="$1"
  if [[ "$here" =~ ^(/.+)/target/mutation-workers/[^/]+/worker-[0-9]+$ ]]; then
    printf '%s\n' "${BASH_REMATCH[1]}"
  elif [[ "$here" == */target/mutation-workers/* ]]; then
    die "cannot find the skill directory of $here (expected <skill>/target/mutation-workers/<run>/worker-N)"
  fi
}

# Build the worker layout clj-mutate creates for source file $3 in $1. Like
# clj-mutate, it links test roots and source siblings whole, personal files
# included; prepare_worker seals them before the suite runs, which this check
# then exercises.
build_check_worker() {
  local skill="$1" worker="$2" source="$3" roots="$4" config root rel next dir child
  mkdir -p "$worker"
  for config in bb.edn deps.edn; do
    if [ -f "$skill/$config" ]; then cp "$skill/$config" "$worker/$config"; fi
  done
  IFS=',' read -r -a root_list <<< "$roots"
  for root in "${root_list[@]}"; do
    [ -n "$root" ] || continue
    [ -d "$skill/$root" ] || die "test root $root is not a directory of $skill"
    mkdir -p "$(dirname "$worker/$root")"
    ln -s "$skill/$root" "$worker/$root"
  done
  # Source overlay: real directories down to the file, siblings linked.
  IFS='/' read -r -a segments <<< "$source"
  rel="${segments[0]}"
  for ((i = 1; i < ${#segments[@]}; i++)); do
    next="${segments[$i]}"
    dir="$skill/$rel"
    mkdir -p "$worker/$rel"
    for child in "$dir"/* "$dir"/.[!.]* "$dir"/..?*; do
      [ -e "$child" ] || [ -L "$child" ] || continue
      [ "${child##*/}" = "$next" ] || ln -sfn "$child" "$worker/$rel/${child##*/}"
    done
    rel="$rel/$next"
  done
  cp "$skill/$source" "$worker/$source"
}

# State of the running --check, read by remove_check_run on exit.
check_skill=""
check_run=""
check_log=""

# Remove this --check run's own folder and log, and target/ when left empty.
remove_check_run() {
  if [ -n "$check_run" ]; then rm -rf -- "$check_run"; fi
  if [ -n "$check_log" ]; then rm -f -- "$check_log"; fi
  if [ -n "$check_skill" ]; then
    rmdir -- "$check_skill/target/mutation-workers" "$check_skill/target" 2> /dev/null || true
  fi
}

# --check: run the unchanged suite through this script in a worker-shaped dir.
self_check() {
  local skill roots="" source worker status summary
  skill="$(pwd -P)"
  [ -f "$skill/deps.edn" ] && [ -d "$skill/src" ] ||
    die "--check must run from a skill directory (deps.edn and src/)"
  if [ "${1:-}" = --test-roots ]; then
    [ -n "${2:-}" ] || die "missing value for --test-roots"
    roots="$2"
    shift 2
  fi
  command -v bb > /dev/null || die "Babashka (bb) is required"
  if [ -z "$roots" ]; then
    roots="$(cd "$skill" && bb -e '(->> (get-in (clojure.edn/read-string (slurp "deps.edn")) [:aliases :test :extra-paths])
                                         (filter #(.isDirectory (clojure.java.io/file %)))
                                         (clojure.string/join ",")
                                         println)')"
  fi
  [ -n "$roots" ] || die "no test roots: pass --test-roots"
  source="$(cd "$skill" && find src -name '*.clj' -type f | LC_ALL=C sort | head -n 1)"
  [ -n "$source" ] || die "no .clj file under $skill/src"
  check_skill="$skill"
  trap remove_check_run EXIT
  mkdir -p "$skill/target/mutation-workers"
  check_run="$(mktemp -d "$skill/target/mutation-workers/check.XXXXXX")"
  check_log="$(mktemp "${TMPDIR:-/tmp}/mutation-suite-check.XXXXXX")"
  worker="$check_run/worker-0"
  build_check_worker "$skill" "$worker" "$source" "$roots"
  echo "mutation-suite --check: $worker (test roots $roots, overlay $source)"
  set +e
  (cd "$worker" && bash "$me" "$@") 2>&1 | tee "$check_log"
  status="${PIPESTATUS[0]}"
  set -e
  summary="$(sed 's/\x1b\[[0-9;]*m//g' "$check_log" | grep -E '^[0-9]+ tests, [0-9]+ assertions' | tail -n 1 || true)"
  if [ "$status" -eq 0 ] && [ -n "$summary" ]; then
    echo "mutation-suite --check PASSED: $summary"
  else
    echo "mutation-suite --check FAILED (exit $status): ${summary:-no test summary}" >&2
    [ "$status" -ne 0 ] || status=1
  fi
  return "$status"
}

if [ "${1:-}" = --check ]; then
  shift
  self_check "$@"
  exit $?
fi

skill="$(worker_skill_dir "$(pwd -P)")"
if [ -n "$skill" ]; then
  prepare_worker "$(pwd -P)" "$skill"
fi
exec clojure -M:test "$@"
