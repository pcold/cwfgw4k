#!/usr/bin/env bash
#
# The gate job records each tree it passes as an artifact named for it, and this
# looks that name up. Whenever it cannot show a pass it exits non-zero and the
# caller runs the gate: no artifact, an expired one, a run that did not pass, an
# API call that failed or answered in a shape this does not know. Skipping is
# the claim that needs proof, so an unknown is a no.
#
# The tree and not a commit, because a squash merge is a new commit whose bytes
# can be exactly the ones a PR's gate tested, and only the tree says so.
#
# A pull request can edit the check.yml that names and fills the artifact, so
# the tree must also be in a commit GitHub holds for the run: its head, or the
# merge it recorded when the PR was behind its base.
#
# A lookup prints one line either way, for the step summary.

set -uo pipefail

tree="${1:-}"
sha_pattern='^[0-9a-f]{40}([0-9a-f]{24})?$'

if ! [[ "${tree}" =~ ${sha_pattern} ]]; then
    echo "usage: $(basename "$0") <tree-sha>" >&2
    exit 2
fi

run_the_gate() {
    echo "Running the gate: $*."
    exit 1
}

scratch=$(mktemp -d) || run_the_gate "could not make a scratch directory"
trap 'rm -rf "${scratch}"' EXIT

# The recorded sha is the run's to write, so it can name a crafted commit with
# this tree and these parents; only recomputing the merge would refuse that.
recorded_merge_holds_tree() {
    local artifact_id="$1" head_sha="$2" recorded commit
    gh api "repos/${GITHUB_REPOSITORY}/actions/artifacts/${artifact_id}/zip" > "${scratch}/proof.zip" || return 1
    recorded=$(unzip -p "${scratch}/proof.zip" gate-passed.txt | head -c 100) || return 1
    [[ "${recorded}" =~ ${sha_pattern} ]] || return 1
    commit=$(gh api "repos/${GITHUB_REPOSITORY}/git/commits/${recorded}") || return 1
    jq -e --arg tree "${tree}" --arg head "${head_sha}" \
        '.tree.sha == $tree and (.parents | length) == 2 and .parents[1].sha == $head' <<<"${commit}" >/dev/null
}

listing=$(gh api "repos/${GITHUB_REPOSITORY}/actions/artifacts?name=gate-passed-${tree}&per_page=100") \
    || run_the_gate "could not list the proofs of tree ${tree}"

# `expired == false` rather than `!= true`, so a field that went missing reads as
# expired.
candidates=$(jq -r '.artifacts[] | select(.expired == false)
    | select((.workflow_run.id | type) == "number" and (.id | type) == "number")
    | "\(.workflow_run.id):\(.id)"' <<<"${listing}") \
    || run_the_gate "the proof listing for tree ${tree} was not in a shape this knows"

for candidate in ${candidates}; do
    run_id="${candidate%:*}"
    artifact_id="${candidate#*:}"
    # A run that cannot be read proves nothing, but another candidate still might.
    run=$(gh api "repos/${GITHUB_REPOSITORY}/actions/runs/${run_id}") || continue
    # The path, because any workflow can upload an artifact under this name. The
    # event, because another trigger checks out a commit the run does not record.
    jq -e '.path == ".github/workflows/check.yml" and .conclusion == "success"
        and (.event == "push" or .event == "pull_request")' <<<"${run}" >/dev/null || continue
    if jq -e --arg tree "${tree}" '.head_commit.tree_id == $tree' <<<"${run}" >/dev/null \
        || { jq -e '.event == "pull_request"' <<<"${run}" >/dev/null \
            && recorded_merge_holds_tree "${artifact_id}" "$(jq -r '.head_sha' <<<"${run}")"; }; then
        echo "Skipping the gate: tree ${tree} already passed in $(jq -r '.html_url' <<<"${run}")."
        exit 0
    fi
done

run_the_gate "no passing run of check.yml has recorded tree ${tree}"
