#!/usr/bin/env bash
set -euo pipefail

apk=${1:?Usage: publish-repository-apk.sh PATH_TO_SIGNED_APK}
branch=homelab-apks
ref="refs/heads/$branch"
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/36.0.0"
expected_signer=d41bcc4a3734af1c732d469a3ab6fdfd2e93e921eb93886cc0dae3cd5e269596

signer=$("$tools/apksigner" verify --print-certs "$apk" |
    awk -F ': ' '/^Signer #[0-9]+ certificate SHA-256 digest:/ {print $2}')
[[ "$signer" == "$expected_signer" ]] || { echo 'APK signer does not match Homelab.' >&2; exit 1; }

badging=$("$tools/aapt2" dump badging "$apk")
package=$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$badging")
version=$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<< "$badging")
code=$(sed -n "s/^package: .*versionCode='\([^']*\)'.*/\1/p" <<< "$badging")
if [[ "$package" != com.homelab.app || ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ||
      ! "$code" =~ ^[1-9][0-9]{0,9}$ || "$code" -gt 2147483647 ]] ||
   grep -q '^application-debuggable' <<< "$badging"; then
    echo 'Expected a non-debuggable Homelab APK with a numeric version.' >&2
    exit 1
fi

size=$(wc -c < "$apk")
if ((size < 1 || size > 100 * 1024 * 1024)); then
    echo 'The APK exceeds the repository file limit.' >&2
    exit 1
fi
digest=$(sha256sum "$apk" | cut -d ' ' -f 1)
path="apk/$digest/Homelab.apk"

remote_tip=$(git ls-remote --refs origin "$ref")
parent_args=()
if [[ -n "$remote_tip" ]]; then
    git fetch --no-tags origin "$ref"
    parent=$(git rev-parse FETCH_HEAD)
    current=$(git show "$parent:update.json" | jq -er '.versionCode | numbers')
    if ((code <= current)); then
        echo "Android version code $code must be greater than published code $current." >&2
        exit 1
    fi
    parent_args=(-p "$parent")
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export GIT_INDEX_FILE="$work/index"
if [[ -n "${parent:-}" ]]; then git read-tree "$parent"; fi
manifest=$(jq -n --arg version "$version" --argjson versionCode "$code" --argjson size "$size" --arg sha256 "$digest" \
    '{version: $version, versionCode: $versionCode, size: $size, sha256: $sha256}')
apk_blob=$(git hash-object -w -- "$apk")
manifest_blob=$(printf '%s\n' "$manifest" | git hash-object -w --stdin)
git update-index --add --cacheinfo "100644,$apk_blob,$path"
git update-index --add --cacheinfo "100644,$apk_blob,Homelab.apk"
git update-index --add --cacheinfo "100644,$manifest_blob,update.json"
tree=$(git write-tree)
commit=$(git commit-tree "$tree" "${parent_args[@]}" -m "Distribute Homelab $version")
git push origin "$commit:$ref"
printf 'Published %s (version code %s) at %s\n' "$version" "$code" "$path"
