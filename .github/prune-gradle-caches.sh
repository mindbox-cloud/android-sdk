#!/usr/bin/env bash
set -euo pipefail

repo=$1
ref=$2

fail_or_warn() {
  if [[ $2 == *"(HTTP 401)"* || ($2 == *"(HTTP 403)"* && $2 != *"rate limit"*) ]]; then
    echo "::error::$1: $2"
    exit 1
  fi
  echo "::warning::$1, the next run retries: $2"
}

list_errors=$(mktemp)
if ! caches=$(gh api --method GET --paginate "repos/$repo/actions/caches" -f ref="$ref" -F per_page=100 --jq '.actions_caches[]' 2>"$list_errors"); then
  fail_or_warn "Could not list the caches of $ref" "$(<"$list_errors")"
  exit 0
fi

printf '%s\n' "$caches" |
  jq --slurp --raw-output '
    map(select(.key | startswith("gradle-home-")))
    | group_by(.key | sub("-[0-9a-f]{40}$"; ""))
    | map(sort_by(.created_at) | .[:-1][])
    | .[]
    | "\(.id)\t\(.key)"' |
  while IFS=$'\t' read -r id key; do
    if output=$(gh api --method DELETE "repos/$repo/actions/caches/$id" 2>&1); then
      echo "Deleted $key"
    elif [[ $output == *"(HTTP 404)"* ]]; then
      echo "Already deleted: $key"
    else
      fail_or_warn "Could not delete $key" "$output"
    fi
  done
