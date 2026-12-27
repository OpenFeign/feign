#!/usr/bin/env bash
#
# Copyright © 2012 The Feign Authors (feign@commonhaus.dev)
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

set -euo pipefail

readonly MARKER='<!-- format-fix -->'
readonly MAX_PATCH_BYTES=50000
readonly MAX_OMITTED_LIST_BYTES=8000
readonly FIX_COMMAND='./mvnw git-code-format:format-code sortpom:sort license:format && ./mvnw -N wrapper:wrapper'

usage() {
  echo "usage: $0 post <pull-request> <patch-file> <head-sha> <run-id> | clear <pull-request>" >&2
  exit 2
}

existing_comment_id() {
  gh api --paginate "repos/$GITHUB_REPOSITORY/issues/$1/comments" \
    --jq ".[] | select(.user.login == \"github-actions[bot]\" and (.body | startswith(\"$MARKER\"))) | .id" \
    | sed -n 1p
}

split_per_file() {
  awk -v dir="$2" '/^diff --git /{if (out) close(out); out = sprintf("%s/%05d.diff", dir, ++n)} out{print > out}' "$1"
}

changed_path() {
  sed -n '1s|^diff --git a/.* b/||p' "$1" | tr -cd '[:alnum:]._/-'
}

changed_lines() {
  awk '/^@@/{hunk=1} hunk&&/^\+/{added++} hunk&&/^-/{removed++} END{printf "+%d -%d", added, removed}' "$1"
}

fence_longer_than_any_backtick_run() {
  awk '{
    line = $0
    while (match(line, /`+/)) {
      if (RLENGTH > longest) longest = RLENGTH
      line = substr(line, RSTART + RLENGTH)
    }
  } END {
    for (n = longest < 3 ? 3 : longest + 1; n > 0; n--) printf "`"
  }' "$1"
}

build_body() {
  local patch=$1 sha=$2 run_id=$3 work=$4
  local fence shown=0 shown_bytes=0 omitted=0 unlisted=0 file path block
  fence=$(fence_longer_than_any_backtick_run "$patch")
  split_per_file "$patch" "$work"

  for file in "$work"/*.diff; do
    path=$(changed_path "$file")
    block="$work/block"
    {
      echo "<details><summary><code>$path</code> ($(changed_lines "$file"))</summary>"
      echo
      echo "${fence}diff"
      cat "$file"
      echo "$fence"
      echo
      echo "</details>"
    } > "$block"
    if [ $((shown_bytes + $(wc -c < "$block"))) -le "$MAX_PATCH_BYTES" ]; then
      cat "$block" >> "$work/shown"
      shown_bytes=$(wc -c < "$work/shown")
      shown=$((shown + 1))
    elif [ "$(wc -c < "$work/omitted")" -le "$MAX_OMITTED_LIST_BYTES" ]; then
      echo "- \`$path\` ($(changed_lines "$file"))" >> "$work/omitted"
      omitted=$((omitted + 1))
    else
      unlisted=$((unlisted + 1))
    fi
  done

  echo "$MARKER"
  echo "### Formatting fix for ${sha:0:7}"
  echo
  echo "The \`format\` check found $((shown + omitted + unlisted)) file(s) to fix. GitHub only accepts suggestions on lines that are part of the pull request diff, so those lines get inline suggestions and this comment covers every file."
  echo
  echo "On the pull request branch, either regenerate it:"
  echo
  echo '```sh'
  echo "$FIX_COMMAND"
  echo '```'
  echo
  echo "or apply the patch this run computed (kept for 7 days):"
  echo
  echo '```sh'
  echo "gh run download $run_id --repo $GITHUB_REPOSITORY --name format-fix --dir format-fix && git apply format-fix/format.patch && rm -r format-fix"
  echo '```'
  echo
  cat "$work/shown"
  if [ $((omitted + unlisted)) -gt 0 ]; then
    echo
    echo "Not shown, to stay within the comment size limit, but part of the patch and of what the command regenerates:"
    echo
    cat "$work/omitted"
    if [ "$unlisted" -gt 0 ]; then
      echo "- and $unlisted more file(s)"
    fi
  fi
}

post() {
  local pr=$1 patch=$2 sha=$3 run_id=$4 work id url
  if ! grep -q '^diff --git ' "$patch"; then
    echo "No fix in $patch, nothing to post" >&2
    return
  fi
  work=$(mktemp -d)
  touch "$work/shown" "$work/omitted"
  build_body "$patch" "$sha" "$run_id" "$work" > "$work/body"
  id=$(existing_comment_id "$pr")
  if [ -n "$id" ]; then
    url=$(gh api -X PATCH "repos/$GITHUB_REPOSITORY/issues/comments/$id" -F "body=@$work/body" --jq .html_url)
  else
    url=$(gh api -X POST "repos/$GITHUB_REPOSITORY/issues/$pr/comments" -F "body=@$work/body" --jq .html_url)
  fi
  echo "$url"
  if [ -n "${GITHUB_OUTPUT:-}" ]; then
    echo "url=$url" >> "$GITHUB_OUTPUT"
  fi
}

clear_comment() {
  local id
  id=$(existing_comment_id "$1")
  if [ -n "$id" ]; then
    gh api -X DELETE "repos/$GITHUB_REPOSITORY/issues/comments/$id"
  fi
}

case "${1:-}" in
  post)
    [ $# -eq 5 ] || usage
    post "$2" "$3" "$4" "$5"
    ;;
  clear)
    [ $# -eq 2 ] || usage
    clear_comment "$2"
    ;;
  *)
    usage
    ;;
esac
