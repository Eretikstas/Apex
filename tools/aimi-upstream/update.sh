#!/usr/bin/env bash
# Bring a new AIMI upstream version into this branch and keep all local changes.
#
# How it works:
#   tools/aimi-upstream/BASE holds the upstream commit this branch was last built on.
#   Our changes are "this branch minus BASE". The script makes one commit with our tree on top of
#   BASE, merges the new upstream into it (a normal 3-way merge), then puts the result back on this
#   branch as one commit. Our .github folder is kept as it is, because this repo cannot push
#   upstream workflow changes.
#
# Usage (from the root of a clean checkout of the build branch):
#   tools/aimi-upstream/update.sh [upstream-branch-or-commit]
# On a conflict the script stops and leaves the merge in a temporary worktree. Fix it there,
# commit, then run: tools/aimi-upstream/update.sh --finish <worktree-path>
set -euo pipefail

UP_URL="https://github.com/MTR93600/OpenApsAIMI"
ROOT="$(git rev-parse --show-toplevel)"
OURS="$(git -C "$ROOT" rev-parse HEAD)"
BASE="$(head -1 "$ROOT/tools/aimi-upstream/BASE")"

finish() {
  local wt="$1" new
  new="$(cat "$wt/.aimi-upstream-new")"
  rm -f "$wt/.aimi-upstream-new"
  git -C "$wt" rm -r -q --ignore-unmatch .github
  git -C "$wt" checkout "$OURS" -- .github
  echo "$new" > "$wt/tools/aimi-upstream/BASE"
  git -C "$wt" add -A
  local tree commit
  tree="$(git -C "$wt" write-tree)"
  commit="$(git -C "$ROOT" commit-tree "$tree" -p "$OURS" \
    -m "AIMI: update from upstream ${new:0:10} and keep local changes [skip ci]")"
  git -C "$ROOT" worktree remove --force "$wt"
  git -C "$ROOT" merge -q --ff-only "$commit"
  echo "Done: $(git -C "$ROOT" log --oneline -1)"
  echo "Now run the AIMI tests: :plugins:aps:testAndroidHostTest and :ui:testAndroidHostTest"
}

if [ "${1:-}" = "--finish" ]; then finish "$2"; exit 0; fi

if [ -n "$(git -C "$ROOT" status --porcelain)" ]; then
  echo "The checkout has changes. Commit them first." >&2; exit 1
fi

TARGET="${1:-dev_OAPSAIMI}"
git -C "$ROOT" fetch -q "$UP_URL" "$TARGET"
NEW="$(git -C "$ROOT" rev-parse FETCH_HEAD)"
git -C "$ROOT" cat-file -e "$BASE^{commit}" 2>/dev/null || git -C "$ROOT" fetch -q "$UP_URL" "$BASE"
if [ "$NEW" = "$BASE" ]; then echo "Already on upstream ${NEW:0:10}."; exit 0; fi

# Our tree with the upstream .github of BASE, as one commit on top of BASE.
IDX="$(mktemp)"
GIT_INDEX_FILE="$IDX" git -C "$ROOT" read-tree "$OURS"
GIT_INDEX_FILE="$IDX" git -C "$ROOT" rm -r -q --cached --ignore-unmatch .github
if git -C "$ROOT" cat-file -e "$BASE:.github" 2>/dev/null; then
  GIT_INDEX_FILE="$IDX" git -C "$ROOT" read-tree --prefix=.github/ "$BASE:.github"
fi
LOCAL_TREE="$(GIT_INDEX_FILE="$IDX" git -C "$ROOT" write-tree)"
rm -f "$IDX"
LOCAL="$(git -C "$ROOT" commit-tree "$LOCAL_TREE" -p "$BASE" -m "local changes on ${BASE:0:10}")"

WT="$(mktemp -d)/aimi-merge"
git -C "$ROOT" worktree add -q --detach "$WT" "$LOCAL"
echo "$NEW" > "$WT/.aimi-upstream-new"
if git -C "$WT" merge -q --no-edit -m "merge upstream ${NEW:0:10}" "$NEW"; then
  finish "$WT"
else
  echo "Conflicts. Fix them in $WT, then: git -C $WT commit -a --no-edit" >&2
  echo "and run: tools/aimi-upstream/update.sh --finish $WT" >&2
  git -C "$WT" diff --name-only --diff-filter=U >&2
  exit 2
fi
