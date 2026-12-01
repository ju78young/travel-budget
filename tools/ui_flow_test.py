#!/usr/bin/env python3
"""화면(assets/www)의 버튼 흐름을 실제 클릭으로 검사한다.

세 가지 환경에서 같은 화면을 돌린다.

  1) 안드로이드 다리 정상    — Kotlin 이 돌려주는 JSON 을 그대로 넣은 스텁
  2) 안드로이드 수신자 규칙  — 실기기와 같이 '다리 자신'을 수신자로 받아야만 실행되는 스텁
  3) 다리 없음(local 폴백)   — 다리가 아예 없어도 화면이 멈추지 않고 JS 저장소·JS 파서로 동작

사진 첨부·크게 보기(확대)·PDF 보관함·ZIP 백업/복원 흐름까지 확인한다.

    python3 tools/ui_flow_test.py
"""
import json
import pathlib
import sys

from playwright.sync_api import sync_playwright

ROOT = pathlib.Path(__file__).resolve().parents[1]
INDEX = ROOT / "app" / "src" / "main" / "assets" / "www" / "index.html"

SMS_WITH_ALERT = (
    "알림\n[Web발신]\n신한카드 1234 승인\n김*수님\n11/30 14:10\n12,000원 일시불\n제주공항 주차장"
)

STUB = """
window.__calls = [];
const S = JSON.stringify(__STATE__);
const P = JSON.stringify(__PARSED__);
function rec(name, args) { window.__calls.push([name].concat([].slice.call(args))); }
const PHOTO = {name: 'new.jpg', url: 'img/sample_receipt.jpg', thumb: 'img/sample_receipt.jpg'};
window.TripBridge = {
  appReady: function () { rec('appReady', arguments); return S; },
  getState: function () { rec('getState', arguments); return S; },
  selectTrip: function (id) { rec('selectTrip', arguments); return S; },
  addTrip: function () { rec('addTrip', arguments); return S; },
  updateTrip: function () { rec('updateTrip', arguments); return S; },
  deleteTrip: function () { rec('deleteTrip', arguments); return S; },
  addEntry: function () { rec('addEntry', arguments); return S; },
  updateEntry: function () { rec('updateEntry', arguments); return S; },
  deleteEntry: function (id) { rec('deleteEntry', arguments); return S; },
  addPhotos: function () {
    rec('addPhotos', arguments);
    window.TripApp.onPhotosPicked([PHOTO]);
  },
  discardPhotos: function (csv) { rec('discardPhotos', arguments); return '{"ok":true}'; },
  addDoc: function () { rec('addDoc', arguments); window.TripApp.onPickerMessage('PDF를 고르는 중…'); },
  openDoc: function (id) { rec('openDoc', arguments); return '{"ok":true}'; },
  deleteDoc: function (id) { rec('deleteDoc', arguments); return S; },
  createBackup: function (all) {
    rec('createBackup', arguments);
    return JSON.stringify({ok: true, name: 'trip-backup-20261130-1505.zip', scope: all ? '전체 여행' : '제주여행',
      size: 1234567, sizeLabel: '1.2MB', entries: 3, photos: 2, docs: 1});
  },
  saveBackup: function (name) { rec('saveBackup', arguments); },
  shareBackup: function (name) { rec('shareBackup', arguments); },
  restoreBackup: function () { rec('restoreBackup', arguments); },
  createPdf: function (dateKey, photos) {
    rec('createPdf', arguments);
    return JSON.stringify({ok: true, name: '여행비정산_제주여행_1130_20261202.pdf', size: 421888,
      sizeLabel: '412KB', pages: 2, entries: 2, photos: photos ? 1 : 0, scope: '11.30 (월) · 1일'});
  },
  savePdf: function (name) { rec('savePdf', arguments); },
  sharePdf: function (name) { rec('sharePdf', arguments); },
  parseSms: function (t) { rec('parseSms', arguments); return P; },
  requestClipboard: function () {
    rec('requestClipboard', arguments);
    window.TripApp.onClipboard('11/30 14:10 12,000원 승인 제주공항 주차장');
  }
};
"""

# 실기기(안드로이드 WebView)와 같은 규칙: 수신자가 다리 자신일 때만 실행된다.
ANDROID_STUB = """
window.__calls = [];
const S = JSON.stringify(__STATE__);
const P = JSON.stringify(__PARSED__);
function guard(name, fn) {
  return function () {
    if (this !== window.TripBridge) {
      throw new Error("Error invoking " + name + ": Java bridge method can't be invoked on a non-injected object");
    }
    window.__calls.push([name].concat([].slice.call(arguments)));
    return fn.apply(this, arguments);
  };
}
window.TripBridge = {
  appReady: guard('appReady', function () { return S; }),
  getState: guard('getState', function () { return S; }),
  selectTrip: guard('selectTrip', function () { return S; }),
  addEntry: guard('addEntry', function () { return S; }),
  updateEntry: guard('updateEntry', function () { return S; }),
  deleteEntry: guard('deleteEntry', function () { return S; }),
  addPhotos: guard('addPhotos', function () {}),
  addDoc: guard('addDoc', function () {}),
  createBackup: guard('createBackup', function () { return '{"ok":false,"message":"no"}'; }),
  parseSms: guard('parseSms', function () { return P; }),
  requestClipboard: guard('requestClipboard', function () {})
};
"""

PARSE_JS = """(text) => {
  const r = window.__tripLocal.debugParseSms(text);
  const d = r.date;
  const pad = (n) => (n < 10 ? '0' : '') + n;
  return Object.assign({}, r, {
    date: d ? d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()) : null
  });
}
"""


def make_stub(template, state, parsed):
    return (template.replace("__STATE__", json.dumps(state, ensure_ascii=False))
                    .replace("__PARSED__", json.dumps(parsed, ensure_ascii=False)))


def main():
    state = json.loads((ROOT / "preview_states.json").read_text(encoding="utf-8"))["main"]
    parsed = json.loads((ROOT / "preview_parsed.json").read_text(encoding="utf-8"))
    entry_id = state["days"][0]["entries"][0]["id"]

    results = []

    def check(name, condition, detail=""):
        results.append((name, bool(condition), detail))

    with sync_playwright() as p:
        browser = p.chromium.launch()
        for phase, fn in (
            ("다리 정상", run_bridge_mode),
            ("안드로이드 수신자 규칙", run_android_mode),
            ("다리 없음(local 폴백)", run_local_mode),
            ("사진 폴백", run_photo_fallback_mode),
        ):
            try:
                fn(browser, check, state, parsed, entry_id, phase)
            except Exception as e:  # 화면이 멈춘 지점을 알려 준다
                check(f"[{phase}] 흐름 중단 없음", False, str(e).splitlines()[0])
        browser.close()

    ok = all(r[1] for r in results)
    for name, passed, detail in results:
        print(("[ OK ] " if passed else "[FAIL] ") + name + (f"  → {detail}" if not passed and detail else ""))
    print(("모두 통과" if ok else "실패 있음") + f" ({sum(1 for r in results if r[1])}/{len(results)})")
    return 0 if ok else 1


def open_page(browser, phase, init_script=None):
    page = browser.new_page(viewport={"width": 412, "height": 915})
    errors = []
    page.on("pageerror", lambda e: errors.append(str(e)))
    if init_script:
        page.add_init_script(init_script)
    page.goto(INDEX.as_uri())
    return page, errors


def run_bridge_mode(browser, check, state, parsed, entry_id, phase):
    page, errors = open_page(browser, phase, make_stub(STUB, state, parsed))
    page.wait_for_selector(".total-amount")

    def calls():
        return page.evaluate("window.__calls")

    def last(name):
        found = [c for c in calls() if c[0] == name]
        return found[-1] if found else None

    tag = f"[{phase}] "
    check(tag + "총 지출 65,500원", page.inner_text(".total-amount").replace("\n", "").replace(" ", "") == "65,500원",
          page.inner_text(".total-amount"))
    check(tag + "카드/현금이 나뉘어 보임",
          page.locator(".card-cell .cell-value").inner_text().strip() == "20,500원"
          and page.locator(".cash-cell .cell-value").inner_text().strip() == "45,000원")
    check(tag + "사진 썰네일이 목록에 보임", page.locator(".thumb").count() == 3,
          page.locator(".thumb").count())

    # 1) 직접 입력 — 현금
    page.click("#openEntry")
    page.wait_for_timeout(150)
    page.fill("#fAmount", "7000")
    page.fill("#fPlace", "수동입력식당")
    page.click("[data-act='pickMethod'][data-m='cash']")
    page.click("[data-act='saveEntry']")
    page.wait_for_timeout(200)
    call = last("addEntry")
    check(tag + "직접 입력 → addEntry(날짜, 사용처, 7000, cash)",
          call and call[1] == state["today"] and call[2] == "수동입력식당" and call[3] == 7000 and call[4] == "cash",
          call)
    check(tag + "저장 후 시트 닫힘", page.locator(".sheet").count() == 0)

    # 2) 사진 첨부 → 저장할 때 사진 이름이 함께 간다
    page.click("#openEntry")
    page.wait_for_timeout(150)
    page.fill("#fAmount", "12000")
    page.fill("#fPlace", "공항 주차비")
    page.click("[data-act='addPhotos']")
    page.wait_for_timeout(250)
    check(tag + "사진 첨부 → addPhotos 호출", ["addPhotos"] in calls())
    check(tag + "시트에 붙인 사진이 보임", page.locator(".pthumb").count() == 1,
          page.locator(".pthumb").count())
    page.click("[data-act='saveEntry']")
    page.wait_for_timeout(200)
    call = last("addEntry")
    check(tag + "사진이 함께 저장됨 (new.jpg)", call and call[7] == "new.jpg", call)
    check(tag + "저장한 사진은 지우지 않음", not [c for c in calls() if c[0] == "discardPhotos"])

    # 3) 시트를 취소하면 새로 붙인 사진 파일을 지운다
    page.click("#openEntry")
    page.wait_for_timeout(150)
    page.click("[data-act='addPhotos']")
    page.wait_for_timeout(200)
    page.click("[data-act='closeSheet']")
    page.wait_for_timeout(150)
    disc = last("discardPhotos")
    check(tag + "취소하면 붙였던 사진 파일 삭제", disc and disc[1] == "new.jpg", disc)

    # 4) 사진 빼기
    page.click("#openEntry")
    page.wait_for_timeout(150)
    page.click("[data-act='addPhotos']")
    page.wait_for_timeout(200)
    page.click("[data-act='removePhoto']")
    page.wait_for_timeout(150)
    disc = last("discardPhotos")
    check(tag + "사진 ✕ → discardPhotos", disc and disc[1] == "new.jpg", disc)
    check(tag + "사진 뺀 뒤 썰네일 0장", page.locator(".pthumb").count() == 0)
    page.click("[data-act='closeSheet']")
    page.wait_for_timeout(150)

    # 5) 내역 수정
    page.click(".entry")
    page.wait_for_timeout(150)
    page.fill("#fAmount", "21000")
    page.click("[data-act='saveEntry']")
    page.wait_for_timeout(200)
    upd = last("updateEntry")
    check(tag + "내역 수정 → updateEntry(id, 21000)", upd and upd[1] == entry_id and upd[4] == 21000, upd)

    # 6) 내역 삭제
    page.click(".entry")
    page.wait_for_timeout(150)
    page.click("[data-act='askDeleteEntry']")
    page.click("[data-act='doDeleteEntry']")
    page.wait_for_timeout(200)
    check(tag + "내역 삭제 → deleteEntry(id)", last("deleteEntry") and last("deleteEntry")[1] == entry_id)

    # 7) 사진 크게 보기 + 확대/닫기/넘기기
    page.click(".thumb")
    page.wait_for_timeout(300)
    check(tag + "썰네일 → 크게 보기 열림", page.locator(".viewer").count() == 1)
    src = page.get_attribute(".viewer-img", "src")
    check(tag + "크게 보기는 원본 사진을 씀", src and "sample" in src, src)
    page.dblclick(".viewer-stage")
    page.wait_for_timeout(250)
    transform = page.get_attribute(".viewer-img", "style")
    check(tag + "두 번 눌러 확대(250%)", transform and "2.5" in transform, transform)
    page.click("[data-act='toggleZoom']")
    page.wait_for_timeout(200)
    check(tag + "확대 버튼으로 원래 크기", "scale(1)" in (page.get_attribute(".viewer-img", "style") or ""))
    page.click(".viewer-arrow.right")
    page.wait_for_timeout(200)
    check(tag + "다음 사진으로 넘김", page.inner_text(".viewer-count").strip() == "2 / 2",
          page.inner_text(".viewer-count"))
    page.evaluate("window.TripApp.handleBack()")
    page.wait_for_timeout(150)
    check(tag + "뒤로가기로 크게 보기 닫힘", page.locator(".viewer").count() == 0)

    # 8) 문서 보관함
    check(tag + "보관한 PDF 가 목록에 보임",
          page.locator(".doc").count() == 1 and "일정표" in page.inner_text(".doc-name"))
    page.click("[data-act='openDoc']")
    page.wait_for_timeout(150)
    check(tag + "PDF 누르면 openDoc 호출", last("openDoc") is not None)
    page.click(".doc-del")
    page.wait_for_timeout(150)
    page.click("[data-act='doDeleteDoc']")
    page.wait_for_timeout(200)
    check(tag + "PDF 삭제 → deleteDoc", last("deleteDoc") is not None)
    page.click("[data-act='addDoc']")
    page.wait_for_timeout(150)
    check(tag + "＋ PDF → addDoc 호출", ["addDoc"] in calls())

    # 9) PDF 내보내기 — 기간 고르기·사진 포함·만들기·저장/공유
    check(tag + "PDF 도구 카드가 보임", page.locator("[data-act='pdfSheet']").count() == 1)
    page.click("[data-act='pdfSheet']")
    page.wait_for_timeout(300)
    check(tag + "PDF 시트가 열림", page.locator(".pdf-seg").count() == 1)
    sheet = page.inner_text(".sheet")
    check(tag + "처음엔 여행 기간 전체", "여행 기간 전체" in sheet and "65,500원" in sheet.replace(" ", ""),
          sheet[:120])
    check(tag + "하루 목록은 기본으로 숨김", page.locator("#pdfDate").count() == 0)

    page.click("[data-act='pdfScope'][data-scope='day']")
    page.wait_for_timeout(200)
    options = page.eval_on_selector_all("#pdfDate option", "els => els.map(e => [e.value, e.textContent])")
    check(tag + "하루만 → 지출이 있는 날짜만 목록에", len(options) == 2 and
          options[0][0] == "2026-12-01" and options[1][0] == "2026-11-30", options)
    check(tag + "하루만 기본값은 그 날 합계", "8,500원" in page.inner_text("#pdfSum").replace(" ", ""),
          page.inner_text("#pdfSum"))

    page.select_option("#pdfDate", "2026-11-30")
    page.wait_for_timeout(150)
    check(tag + "날짜를 바꾸면 합계가 바뀜", "57,000원" in page.inner_text("#pdfSum").replace(" ", ""),
          page.inner_text("#pdfSum"))
    check(tag + "그 날 건수 2건", "2건" in page.inner_text("#pdfSum"))

    page.check("#pdfPhotos")
    page.wait_for_timeout(150)
    check(tag + "사진 포함을 켜면 안내가 바뀜", "사진 1장" in page.inner_text(".sheet"), page.inner_text(".sheet")[-120:])

    page.click("[data-act='pdfMake']")
    page.wait_for_timeout(400)
    made = last("createPdf")
    check(tag + "PDF 만들기 → createPdf(날짜, 사진포함)", made and made[1] == "2026-11-30" and made[2] is True, made)
    result = page.inner_text(".sheet")
    check(tag + "결과에 쪽수·용량·파일 이름", "2쪽" in result and "412KB" in result and "여행비정산" in result, result[:120])

    page.click("[data-act='savePdf']")
    page.wait_for_timeout(150)
    check(tag + "폰에 저장 → savePdf(name)", last("savePdf") and
          last("savePdf")[1] == "여행비정산_제주여행_1130_20261202.pdf", last("savePdf"))
    page.click("[data-act='sharePdf']")
    page.wait_for_timeout(150)
    check(tag + "공유하기 → sharePdf(name)", last("sharePdf") is not None)
    page.click("[data-act='closeSheet']")
    page.wait_for_timeout(150)

    # 전체 기간은 사진 없이
    page.click("[data-act='pdfSheet']")
    page.wait_for_timeout(200)
    page.click("[data-act='pdfScope'][data-scope='all']")
    page.wait_for_timeout(150)
    page.uncheck("#pdfPhotos")
    page.wait_for_timeout(100)
    page.click("[data-act='pdfMake']")
    page.wait_for_timeout(400)
    made = last("createPdf")
    check(tag + "전체 기간 · 사진 없이 → createPdf('', false)", made and made[1] == "" and made[2] is False, made)
    page.click("[data-act='closeSheet']")
    page.wait_for_timeout(150)

    # 10) 백업 만들기 → 저장/공유
    page.click("[data-act='backupSheet']")
    page.wait_for_timeout(150)
    page.click("[data-act='makeBackup'][data-all='0']")
    page.wait_for_timeout(250)
    check(tag + "이 여행만 백업 → createBackup(false)", last("createBackup") and last("createBackup")[1] is False,
          last("createBackup"))
    check(tag + "백업 결과(파일 이름·크기)가 보임",
          "trip-backup" in page.inner_text(".sheet") and "1.2MB" in page.inner_text(".sheet"))
    page.click("[data-act='saveBackup']")
    page.wait_for_timeout(150)
    check(tag + "폰에 저장 → saveBackup(name)", last("saveBackup") and
          last("saveBackup")[1] == "trip-backup-20261130-1505.zip", last("saveBackup"))
    page.click("[data-act='shareBackup']")
    page.wait_for_timeout(150)
    check(tag + "공유하기 → shareBackup(name)", last("shareBackup") is not None)
    page.click("[data-act='closeSheet']")
    page.wait_for_timeout(150)

    # 11) 복원
    page.click("[data-act='backupSheet']")
    page.wait_for_timeout(120)
    page.click("[data-act='restoreBackup']")
    page.wait_for_timeout(150)
    check(tag + "백업 파일 복원 → restoreBackup 호출", ["restoreBackup"] in calls())
    restored = json.loads(json.dumps(state))
    restored["total"] = 999_000
    page.evaluate("(s) => window.TripApp.onRestoreResult({ok:true, entries:2, photos:1, docs:1, state:s})", restored)
    page.wait_for_timeout(250)
    check(tag + "복원 결과로 화면이 새로 그려짐",
          page.inner_text(".total-amount").replace("\n", "").replace(" ", "") == "999,000원",
          page.inner_text(".total-amount"))
    check(tag + "복원 안내 토스트", "복원했습니다" in page.inner_text("#toast"), page.inner_text("#toast"))

    # 12) 문자 등록
    page.click("#openSms")
    page.wait_for_timeout(120)
    page.click("[data-act='paste']")
    page.wait_for_timeout(200)
    check(tag + "붙여넣기 → requestClipboard", ["requestClipboard"] in calls())
    page.click("[data-act='analyze']")
    page.wait_for_timeout(200)
    check(tag + "문자 분석 → 금액 12,000", page.input_value("#pAmount").replace(",", "") == "12000")
    page.click("[data-act='register']")
    page.wait_for_timeout(200)
    call = last("addEntry")
    check(tag + "문자 등록 → addEntry(카드, 14:10)", call and call[4] == "card" and call[6] == "14:10", call)

    check(tag + "자바스크립트 오류 없음", not errors, errors)
    page.close()


def run_android_mode(browser, check, state, parsed, entry_id, phase):
    """실기기 규칙(수신자 확인)에서도 화면이 뜨고 문자가 분석되어야 한다."""
    page, errors = open_page(browser, phase, make_stub(ANDROID_STUB, state, parsed))
    page.wait_for_timeout(400)
    tag = f"[{phase}] "

    body = page.inner_text("#app")
    check(tag + "'불러오는 중…' 에 멈추지 않음", "불러오는 중" not in body, body[:40])
    check(tag + "총 지출이 그려짐", page.locator(".total-amount").count() == 1
          and page.inner_text(".total-amount").replace("\n", "").replace(" ", "") == "65,500원")
    check(tag + "안드로이드 다리를 실제로 호출", page.evaluate("window.__calls.length") > 0)

    page.click("#openSms")
    page.fill("#smsText", SMS_WITH_ALERT)
    page.click("[data-act='analyze']")
    page.wait_for_timeout(250)
    check(tag + "알림 머리말 문자 분석 성공", page.locator("#pAmount").count() == 1)
    check(tag + "분석 금액 12,000원", page.input_value("#pAmount").replace(",", "") == "12000",
          page.input_value("#pAmount") if page.locator("#pAmount").count() else "")

    page.evaluate("window.TripApp.handleBack()")
    page.wait_for_timeout(150)
    check(tag + "뒤로가기로 분석 시트 닫힘", page.locator(".sheet").count() == 0)
    page.click("#openEntry")
    page.wait_for_timeout(150)
    page.fill("#fAmount", "3000")
    page.click("[data-act='saveEntry']")
    page.wait_for_timeout(200)
    adds = [c for c in page.evaluate("window.__calls") if c[0] == "addEntry"]
    check(tag + "실기기 규칙에서도 저장 호출됨", len(adds) == 1, adds)
    check(tag + "자바스크립트 오류 없음", not errors, errors)
    page.close()


def run_photo_fallback_mode(browser, check, state, parsed, entry_id, phase):
    """기기가 file:// 사진을 막아도 다리의 data URL 로 한 번 더 시도해야 한다."""
    blocked = json.loads(json.dumps(state))
    blocked["days"][0]["entries"][0]["photos"] = [
        {"name": "blocked.jpg", "url": "file:///blocked/blocked.jpg", "thumb": "file:///blocked/blocked.jpg"}
    ]
    extra = (
        "\nwindow.TripBridge.imageData = function (name, thumb) {"
        " window.__calls.push(['imageData', name, thumb]);"
        " return 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=='; };\n"
    )
    stub = make_stub(STUB, blocked, parsed) + extra
    page, errors = open_page(browser, phase, stub)
    page.wait_for_selector(".thumb img", state="attached")
    page.wait_for_timeout(600)
    tag = f"[{phase}] "
    src = page.get_attribute(".thumb img", "src")
    check(tag + "막힌 file:// 사진은 data URL 로 대신 그림", src and src.startswith("data:image"), src)
    calls = page.evaluate("window.__calls")
    check(tag + "사진 폴백은 다리의 imageData 를 씀",
          any(c[0] == "imageData" for c in calls), calls)
    check(tag + "자바스크립트 오류 없음", not errors, errors)
    page.close()


def run_local_mode(browser, check, state, parsed, entry_id, phase):
    """다리가 없어도 JS 저장소·JS 파서로 앱이 동작해야 한다."""
    page, errors = open_page(browser, phase)
    page.wait_for_selector(".total-amount")
    tag = f"[{phase}] "
    page.evaluate("() => { try { localStorage.clear(); } catch (e) {} }")
    page.reload()
    page.wait_for_selector(".total-amount")

    check(tag + "빈 여행으로 화면이 뜸", page.inner_text(".total-amount").replace("\n", "").replace(" ", "") == "0원",
          page.inner_text(".total-amount"))
    check(tag + "기기 저장 모드 안내가 보임", page.locator(".mode-note").count() == 1)

    parsed_js = page.evaluate(PARSE_JS, SMS_WITH_ALERT)
    check(tag + "JS 파서: 금액 12,000", parsed_js["amount"] == 12000, parsed_js)
    check(tag + "JS 파서: 사용처 제주공항 주차장", parsed_js["place"] == "제주공항 주차장", parsed_js)

    # 직접 입력 → 더하기
    page.click("#openEntry")
    page.wait_for_timeout(150)
    page.fill("#fAmount", "12000")
    page.fill("#fPlace", "주차비")
    page.click("[data-act='saveEntry']")
    page.wait_for_timeout(200)
    check(tag + "직접 입력 후 총 12,000원",
          page.inner_text(".total-amount").replace("\n", "").replace(" ", "") == "12,000원",
          page.inner_text(".total-amount"))
    check(tag + "내역 카드에 사용처 표시", "주차비" in page.inner_text("#app"))

    # 현금으로 한 건 더
    page.click("#openEntry")
    page.wait_for_timeout(150)
    page.fill("#fAmount", "8000")
    page.fill("#fPlace", "횟집")
    page.click("[data-act='pickMethod'][data-m='cash']")
    page.click("[data-act='saveEntry']")
    page.wait_for_timeout(200)
    check(tag + "현금 합계 8,000원", page.locator(".cash-cell .cell-value").inner_text().strip() == "8,000원",
          page.locator(".cash-cell .cell-value").inner_text())

    page.reload()
    page.wait_for_selector(".total-amount")
    check(tag + "새로고침 후에도 기록 유지",
          page.inner_text(".total-amount").replace("\n", "").replace(" ", "") == "20,000원",
          page.inner_text(".total-amount"))

    check(tag + "자바스크립트 오류 없음", not errors, errors)
    page.close()


if __name__ == "__main__":
    sys.exit(main())
