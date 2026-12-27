#!/bin/bash
# 서명하고 공증까지 마친 macOS DMG를 만든다. 준비 방법은 README의 "배포"를 본다.
# 사용법: scripts/release-mac.sh [arm64|x86_64]  (기본값은 이 Mac의 칩. x86_64가 Intel용)
# SIGN_IDENTITY: 인증서가 여러 개일 때 쓸 이름 또는 해시
# NOTARY_PROFILE: notarytool에 저장한 프로필 이름 (기본값 whybuy-notary)
set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "오류: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }

profile="${NOTARY_PROFILE:-whybuy-notary}"
binaries="composeApp/build/compose/binaries/main"
app="$binaries/app/WhyBuy.app"

step "준비 상태 확인"
# DMG는 빌드에 쓴 JDK와 같은 칩에서만 실행되므로 칩에 맞는 JDK를 고른다.
arch="${1:-$(uname -m)}"
case "$arch" in arm64|x86_64) ;; *) fail "칩은 arm64나 x86_64로 적으세요." ;; esac
JAVA_HOME="$(/usr/libexec/java_home -F -v 21 -a "$arch" 2>/dev/null)" || fail "$arch용 JDK 21이 없습니다."
export JAVA_HOME
echo "칩: $arch ($JAVA_HOME)"
identity="${SIGN_IDENTITY:-}"
if [ -z "$identity" ]; then
    found="$(security find-identity -v -p codesigning | sed -n 's/.*"\(Developer ID Application: .*\)"$/\1/p' | sort -u)"
    [ -n "$found" ] || fail "Developer ID Application 인증서가 키체인에 없습니다."
    [ "$(echo "$found" | wc -l)" -eq 1 ] || fail "인증서가 여러 개입니다. SIGN_IDENTITY로 하나를 지정하세요.
$found"
    identity="$found"
fi
echo "서명: $identity"
xcrun notarytool history --keychain-profile "$profile" >/dev/null ||
    fail "공증 프로필($profile)을 쓸 수 없습니다. 먼저 실행하세요: xcrun notarytool store-credentials $profile"

step "테스트와 빌드"
./gradlew :composeApp:jvmTest :composeApp:packageDmg "-Pwhybuy.signIdentity=$identity"
[ "$(lipo -archs "$app/Contents/MacOS/WhyBuy")" = "$arch" ] || fail "앱이 $arch용으로 만들어지지 않았습니다."
codesign --verify --deep --strict "$app" || fail "앱 서명이 올바르지 않습니다."
signature="$(codesign -dvv "$app" 2>&1)"
[[ "$signature" == *"Authority=Developer ID Application"* ]] ||
    fail "앱이 Developer ID로 서명되지 않았습니다."

built="$(ls -t "$binaries"/dmg/*.dmg | head -1)"
# 두 칩의 DMG가 같은 이름으로 나와 서로 덮어쓰지 않게 다른 폴더로 옮긴다.
mkdir -p "$binaries/release"
dmg="$binaries/release/$(basename "$built" .dmg)-$arch.dmg"
mv -f "$built" "$dmg"
codesign --force --timestamp --sign "$identity" "$dmg"

step "Apple에 공증 요청 (보통 몇 분 걸립니다)"
result="$(mktemp)"
trap 'rm -f "$result"' EXIT
xcrun notarytool submit "$dmg" --keychain-profile "$profile" --wait --output-format json >"$result" ||
    { cat "$result" >&2; fail "공증 요청에 실패했습니다."; }
status="$(plutil -extract status raw -o - "$result")"
if [ "$status" != "Accepted" ]; then
    xcrun notarytool log "$(plutil -extract id raw -o - "$result")" --keychain-profile "$profile" >&2 || true
    fail "공증이 거부됐습니다. (상태: $status)"
fi

step "공증 결과 첨부와 확인"
xcrun stapler staple "$dmg"
xcrun stapler validate "$dmg"
spctl --assess --type open --context context:primary-signature --verbose "$dmg" ||
    fail "macOS가 이 DMG를 허용하지 않습니다. 배포하지 마세요."

echo
echo "완료: $dmg"
