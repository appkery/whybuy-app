#!/bin/bash
# 서명하고 공증까지 마친 macOS DMG를 만든다. 준비 방법은 README의 "배포"를 본다.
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
codesign --verify --deep --strict "$app" || fail "앱 서명이 올바르지 않습니다."
signature="$(codesign -dvv "$app" 2>&1)"
[[ "$signature" == *"Authority=Developer ID Application"* ]] ||
    fail "앱이 Developer ID로 서명되지 않았습니다."

dmg="$(ls -t "$binaries"/dmg/*.dmg | head -1)"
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
