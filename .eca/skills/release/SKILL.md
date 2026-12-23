---
name: release
description: Release cli-tools - update CHANGES.md for the current milestone, commit, tag, push (a GitHub Action deploys to Clojars), and create the next milestone.
---

# Release cli-tools

Pushing a tag such as `1.4.0` (no `v` prefix) runs `.github/workflows/release.yml`, which deploys that version to Clojars.

**Never deploy locally.** Clojars rejects redeploying a version, so a manual deploy makes the Action fail.

Stop and ask the user if any check below fails.

## 1. Sync

    git fetch --tags origin
    git checkout main
    git pull --ff-only

The working tree must be clean.

## 2. Identify the milestone

    gh api "repos/hlship/cli-tools/milestones?state=open"

- There must be exactly one open milestone. Its title is the version; its number is used in links.
- It must have no open issues or PRs:

      gh api "repos/hlship/cli-tools/issues?milestone=<number>&state=all"

- Report any issues closed since the last release that have no milestone.
- The tag for this version must not already exist.

## 3. Verify

    clojure -X:test
    clojure -X:1.11:test
    clojure -M:lint

## 4. Update CHANGES.md

- Compare the milestone's items with `git log <last tag>..HEAD`, so that every user-visible change is listed.
- Add (or finalize an `UNRELEASED`) section at the top, headed `# X.Y.Z -- D Mon YYYY`.
- Refer to issues as `[#N](https://github.com/hlship/cli-tools/issues/N)`.
- End the section with:

      [Closed Issues](https://github.com/hlship/cli-tools/milestone/<number>?closed=1)

## 5. Commit and push

Commit as `chore: prep for X.Y.Z`, push `main`, and wait for the CI workflow on that commit to pass (`gh run list --commit <sha>`, `gh run watch <run id> --exit-status`). The release workflow runs no tests.

## 6. Tag

Show the user the version and commit, and get confirmation: a Clojars release can't be overwritten. Then create a lightweight tag and push only that tag:

    git tag X.Y.Z
    git push origin X.Y.Z

## 7. Confirm the release

Watch the Release run (`gh run list --workflow release.yml`, `gh run watch <run id> --exit-status`), then check that the version appears at <https://clojars.org/io.github.hlship/cli-tools>. If the run fails, report it; don't move the tag or deploy by hand without asking.

## 8. Roll the milestone

Close the released milestone:

    gh api -X PATCH repos/hlship/cli-tools/milestones/<number> -f state=closed

Ask the user whether the next release is a patch, minor or major, showing the resulting version for each. Then create it:

    gh api repos/hlship/cli-tools/milestones -f title=X.Y.Z
