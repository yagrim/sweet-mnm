#!/usr/bin/env bash
# Make release notes from the pull requests merged since the last release.
# The script puts each pull request in one section: Features, Fixes, Infrastructure, Bumps or Other.
# Pull requests from Dependabot always go to "Bumps".
# It uses the labels of the issues that the pull request closes first.
# If the pull request closes no issue, it uses the labels of the pull request.
# If there are no labels, or no label agrees with a section, the pull request goes to "Other".
#
# Usage: ./scripts/release_notes.sh [NEW_TAG]
#   NEW_TAG  Optional. The tag of the new release, for example v1.10.0.
#            The script uses it in the "Full Changelog" link. Default: the base branch.
#            If the tag exists, the script ignores pull requests merged after it.
# Optional environment variables:
#   BASE_BRANCH   The branch that the pull requests merge into. Default: main.
#   PREVIOUS_TAG  The tag of the last release. Default: the latest GitHub release
#                 that is not a draft and is not NEW_TAG.
#   OUTPUT_FILE   The output file. Default: RELEASE_NOTES.md in the root of the project.
# Requires: gh (with authentication), jq, git.

set -euo pipefail

# Labels for each section. When a pull request has labels of more than one section,
# the first section in this order wins: Fixes, Features, Infrastructure.
readonly FIX_LABELS='["bug"]'
readonly FEATURE_LABELS='["feature", "ux"]'
readonly INFRASTRUCTURE_LABELS='["infrastructure", "ci", "refactor", "docs", "dependencies", "github_actions", "java"]'

ROOT_DIR="$(git rev-parse --show-toplevel)"
readonly ROOT_DIR
readonly BASE_BRANCH="${BASE_BRANCH:-main}"
readonly OUTPUT_FILE="${OUTPUT_FILE:-$ROOT_DIR/RELEASE_NOTES.md}"
readonly NEW_TAG="${1:-}"

for tool in gh jq git; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "Error: '$tool' is not installed." >&2
        exit 1
    fi
done

REPO="$(gh repo view --json nameWithOwner -q .nameWithOwner)"
readonly REPO

# Note: in the release workflow, the new release exists already. Thus the script must ignore NEW_TAG.
if [[ -z "${PREVIOUS_TAG:-}" ]]; then
    PREVIOUS_TAG="$(gh release list --repo "$REPO" --exclude-drafts --limit 100 \
        --json tagName,createdAt \
        --jq "[.[] | select(.tagName != \"$NEW_TAG\")] | sort_by(.createdAt) | last | .tagName // empty")"
fi
readonly PREVIOUS_TAG
if [[ -z "$PREVIOUS_TAG" ]]; then
    echo "Error: there is no previous release. Set PREVIOUS_TAG." >&2
    exit 1
fi

# Get the date of a tag from the GitHub API, not from the local tags:
# local tags can be different from the remote tags. Writes nothing if the tag does not exist.
tag_date() {
    local date
    if date="$(gh api "repos/$REPO/commits/$1" --jq .commit.committer.date 2>/dev/null)"; then
        echo "$date"
    fi
}

SINCE="$(tag_date "$PREVIOUS_TAG")"
readonly SINCE
if [[ -z "$SINCE" ]]; then
    echo "Error: the tag '$PREVIOUS_TAG' does not exist." >&2
    exit 1
fi

UNTIL=""
if [[ -n "$NEW_TAG" ]]; then
    UNTIL="$(tag_date "$NEW_TAG")"
fi
readonly UNTIL

if [[ -n "$UNTIL" ]]; then
    # The range includes its start. The pull request of the PREVIOUS_TAG commit is part
    # of the previous release, thus the range starts one second after it.
    START="$(jq -rn --arg date "$SINCE" '$date | fromdateiso8601 + 1 | todate')"
    MERGED_FILTER="merged:$START..$UNTIL"
    echo "Collecting pull requests merged into $BASE_BRANCH from $PREVIOUS_TAG ($SINCE) to $NEW_TAG ($UNTIL)..." >&2
else
    MERGED_FILTER="merged:>$SINCE"
    echo "Collecting pull requests merged into $BASE_BRANCH since $PREVIOUS_TAG ($SINCE)..." >&2
fi
readonly MERGED_FILTER

# shellcheck disable=SC2016 # The $ signs are GraphQL variables, not shell variables.
readonly QUERY='
query($searchQuery: String!, $endCursor: String) {
  search(type: ISSUE, query: $searchQuery, first: 100, after: $endCursor) {
    pageInfo { hasNextPage endCursor }
    nodes {
      ... on PullRequest {
        number
        title
        url
        mergedAt
        author { login __typename }
        labels(first: 50) { nodes { name } }
        closingIssuesReferences(first: 20) {
          nodes { labels(first: 50) { nodes { name } } }
        }
      }
    }
  }
}'

PULL_REQUESTS="$(gh api graphql --paginate \
    -f query="$QUERY" \
    -f searchQuery="repo:$REPO is:pr is:merged base:$BASE_BRANCH $MERGED_FILTER" \
    --jq '.data.search.nodes[]' | jq -s 'sort_by(.mergedAt)')"
readonly PULL_REQUESTS

# Write the lines of one section. Each line has the same format as the GitHub release notes.
section_lines() {
    local section="$1"
    jq -r \
        --arg section "$section" \
        --argjson fix "$FIX_LABELS" \
        --argjson feature "$FEATURE_LABELS" \
        --argjson infra "$INFRASTRUCTURE_LABELS" '
        def has_any($names): any(.[]; . as $l | $names | index($l));
        def section_of:
            if .author.__typename == "Bot" and .author.login == "dependabot" then "Bumps" else
            ([.closingIssuesReferences.nodes[].labels.nodes[].name] | unique) as $issue_labels
            | (if ($issue_labels | length) > 0 then $issue_labels
               else [.labels.nodes[].name] end) as $labels
            | if   ($labels | has_any($fix))     then "Fixes"
              elif ($labels | has_any($feature)) then "Features"
              elif ($labels | has_any($infra))   then "Infrastructure"
              else "Other" end
            end;
        # Bots, for example Dependabot, are not shown as authors.
        def by_author:
            if .author == null then " by @ghost"
            elif .author.__typename == "Bot" then ""
            else " by @\(.author.login)" end;
        .[]
        | select(section_of == $section)
        | "* \(.title)\(by_author) in \(.url)"' <<<"$PULL_REQUESTS"
}

# Get the "New Contributors" section from the notes that GitHub generates.
# Bots, for example Dependabot, are not contributors: the script removes them.
# If no contributor stays, the script writes no section.
new_contributors() {
    local tag="${NEW_TAG:-release-notes-preview}"
    gh api "repos/$REPO/releases/generate-notes" \
        -f tag_name="$tag" \
        -f target_commitish="$BASE_BRANCH" \
        -f previous_tag_name="$PREVIOUS_TAG" \
        --jq .body 2>/dev/null \
        | awk '
            /^## New Contributors/ { found = 1; next }
            /^\*\*Full Changelog\*\*/ { found = 0 }
            found && /^\* @/ && !/^\* @[^ ]*\[bot\] / { people = people $0 "\n" }
            END { if (people != "") printf "## New Contributors\n%s", people }' \
        || true
}

{
    echo "## What's Changed"
    for section in Features Fixes Infrastructure Bumps Other; do
        lines="$(section_lines "$section")"
        if [[ -n "$lines" ]]; then
            echo
            echo "### $section"
            echo
            echo "$lines"
        fi
    done

    contributors="$(new_contributors)"
    if [[ -n "$contributors" ]]; then
        echo
        echo "$contributors"
    fi

    echo
    echo "**Full Changelog**: https://github.com/$REPO/compare/$PREVIOUS_TAG...${NEW_TAG:-$BASE_BRANCH}"
} >"$OUTPUT_FILE"

COUNT="$(jq 'length' <<<"$PULL_REQUESTS")"
echo "Wrote $COUNT pull requests to $OUTPUT_FILE" >&2
