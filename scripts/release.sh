#!/usr/bin/env bash
#
# Cut a release: beta or stable.
#
# Usage: ./scripts/release.sh beta|stable [X.Y.Z] [--dry-run] [--yes] [--skip-checks]
#
# The version comes from the tags.
#   beta    v0.1.0-beta.1 -> v0.1.0-beta.2, and v0.1.0 -> v0.1.1-beta.1
#   stable  v0.1.0-beta.2 -> v0.1.0
# X.Y.Z chooses another number. With `beta` it is the version the beta leads to.
# Without any tag, the number is the one in Cargo.toml.
#
# The notes are written by hand in RELEASE_NOTES_<tag>.md and committed first;
# their first line is **the title**.
#
# Pushing the tag is what publishes: see docs/RELEASING.md.

set -euo pipefail

cd "$(dirname "$0")/.."

RELEASE_BRANCH="main"
VERSION_RE='^v(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)(-beta\.[1-9][0-9]{0,2})?$'

die() {
	echo "Error: $1" >&2
	exit 1
}

TYPE="" BASE=""
DRY_RUN=0 SKIP_CHECKS=0 ASSUME_YES=0

for arg in "$@"; do
	case "$arg" in
		beta | stable)
			[ -z "$TYPE" ] || die "Choose beta or stable once."
			TYPE="$arg"
			;;
		--dry-run) DRY_RUN=1 ;;
		--skip-checks) SKIP_CHECKS=1 ;;
		--yes | -y) ASSUME_YES=1 ;;
		*)
			[[ "$arg" =~ ^v?([0-9]+\.[0-9]+\.[0-9]+)$ ]] && [ -z "$BASE" ] || die "Unknown argument: $arg"
			BASE="${BASH_REMATCH[1]}"
			;;
	esac
done

[ -n "$TYPE" ] || die "Usage: ./scripts/release.sh beta|stable [X.Y.Z] [--dry-run] [--yes] [--skip-checks]"

if [ "$TYPE" = stable ] && [ "$DRY_RUN$ASSUME_YES" = 00 ] && [ ! -t 0 ]; then
	die "A stable asks for confirmation and there is no terminal. Run it again with --yes."
fi

[ "$DRY_RUN" = 0 ] || echo "DRY RUN: nothing will be committed, tagged or pushed."

# --- Repository ------------------------------------------------------------

branch=$(git rev-parse --abbrev-ref HEAD)
[ "$branch" = "$RELEASE_BRANCH" ] || die "On branch '$branch'. Releases are cut from '$RELEASE_BRANCH'."

if [ -n "$(git status --porcelain)" ]; then
	git status --short
	[ "$DRY_RUN" = 1 ] || die "Commit or stash these changes first."
	echo "   A real run would stop here."
fi

# The version is computed from the tags, so an unreachable origin is not a detail.
if ! git fetch --quiet --tags origin "$RELEASE_BRANCH"; then
	[ "$DRY_RUN" = 1 ] || die "Could not reach origin to read the published versions."
	echo "   Could not reach origin; using the tags already here."
fi
behind=$(git rev-list --count "HEAD..origin/$RELEASE_BRANCH")
[ "$behind" = 0 ] || die "$RELEASE_BRANCH is $behind commit(s) behind origin. Pull first."
ahead=$(git rev-list --count "origin/$RELEASE_BRANCH..HEAD")
[ "$ahead" = 0 ] || echo "   $ahead local commit(s) will be pushed with the release."

# --- Version ---------------------------------------------------------------

# Newest first, with a stable after its own betas.
versions=$(git -c versionsort.suffix=-beta. tag --merged HEAD --sort=-v:refname -l 'v*' |
	grep -E "$VERSION_RE" || true)
current=$(head -n 1 <<<"$versions")

if [ -z "$BASE" ]; then
	if [ -z "$current" ]; then
		BASE=$(sed -n 's/^version = "\([0-9.]*\)"$/\1/p' Cargo.toml)
	else
		BASE=${current#v}
		BASE=${BASE%-beta.*}
		if [ "$TYPE" = beta ] && [[ "$current" != *-beta.* ]]; then
			BASE="${BASE%.*}.$((${BASE##*.} + 1))"
		fi
	fi
fi

if [ "$TYPE" = beta ]; then
	last=$(grep -E "^v${BASE//./\\.}-beta\." <<<"$versions" | head -n 1 || true)
	TAG="v$BASE-beta.$((${last##*.} + 1))"
else
	TAG="v$BASE"
fi

# The limits keep the Android version code in range: see android/app/build.gradle.kts.
[[ "$TAG" =~ $VERSION_RE ]] || die "$TAG is not a valid version."
! git rev-parse --verify --quiet "refs/tags/$TAG" >/dev/null || die "$TAG already exists. Give the next version as X.Y.Z."
if [ -n "$current" ]; then
	# sort -V puts `~` before the end of the line, so a beta sorts below its stable.
	newest=$(printf '%s\n%s\n' "${current/-beta/\~beta}" "${TAG/-beta/\~beta}" | sort -V | tail -n 1)
	[ "$newest" = "${TAG/-beta/\~beta}" ] || die "$TAG is older than $current, which is already published."
fi
echo "${current:-no version yet} -> $TAG ($TYPE)"

# --- Notes -----------------------------------------------------------------

NOTES_FILE="RELEASE_NOTES_$TAG.md"

[ -f "$NOTES_FILE" ] || die "Write $NOTES_FILE and commit it first."
IFS= read -r first <"$NOTES_FILE" || true
[[ "$first" =~ ^\*\*(.+)\*\*$ ]] || die "The first line of $NOTES_FILE must be **the release title**."
if ! git cat-file -e "HEAD:$NOTES_FILE" 2>/dev/null; then
	[ "$DRY_RUN" = 1 ] || die "Commit $NOTES_FILE first."
	echo "   $NOTES_FILE is not committed. A real run would stop here."
fi

# --- Checks ----------------------------------------------------------------

if [ "$SKIP_CHECKS" = 1 ]; then
	echo "Checks skipped (--skip-checks)."
else
	python3 scripts/check.py rust
	python3 scripts/check.py android
	python3 scripts/check-android-locales.py
	if [ -n "$(git status --porcelain)" ] && [ "$DRY_RUN" = 0 ]; then
		git status --short
		die "The checks changed files in the tree."
	fi
fi

# --- Publish ---------------------------------------------------------------

echo
echo "Notes for $TAG:"
sed 's/^/   /' "$NOTES_FILE"

if [ "$DRY_RUN" = 1 ]; then
	echo "A real run would then:"
	echo "   git tag $TAG"
	echo "   git push origin $RELEASE_BRANCH && git push origin $TAG"
	echo "   remove $NOTES_FILE from the branch and push"
	echo "Dry run complete: nothing was changed."
	exit 0
fi

if [ "$TYPE" = stable ] && [ "$ASSUME_YES" = 0 ]; then
	read -r -p "Publish $TAG as a stable version? (y/N) " answer || answer=""
	[[ "$answer" =~ ^[yY]([eE][sS])?$ ]] || die "Cancelled. Nothing was changed."
fi

git tag "$TAG"

# The tag goes last: it is what gets published, so the branch has to hold it first.
git push origin "$RELEASE_BRANCH" ||
	die "The branch was not pushed and nothing is published. Delete the local tag with 'git tag -d $TAG' before trying again."
git push origin "refs/tags/$TAG" ||
	die "The tag was not pushed and nothing is published. Try again with 'git push origin $TAG'."

# The tag keeps the notes; the branch does not collect one file per release.
git rm --quiet "$NOTES_FILE"
git commit --quiet -m "chore(release): remove the notes of $TAG [skip ci]"
git push origin "$RELEASE_BRANCH" ||
	die "$TAG is being published, but the last commit was not pushed. Run 'git push origin $RELEASE_BRANCH'."

echo "$TAG pushed. GitHub builds, signs and publishes it now."
