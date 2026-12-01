#!/usr/bin/env python3
"""PDF 내보내기 화면을 실제로 눌러 가며 캡처한다.

앱과 같은 HTML/CSS/JS 를 안드로이드 다리 스텁(ui_flow_test.py 와 같은 것)으로 열고,
`📄 PDF로 내보내기` 카드 → 시트 → 만들기 결과까지 눌러 PNG 로 남긴다.

    python3 tools/pdf_shots.py

결과: shots/pdf_tool.png, shots/pdf_sheet.png, shots/pdf_sheet_day.png, shots/pdf_result.png
"""
import json
import pathlib
import sys

from playwright.sync_api import sync_playwright

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import ui_flow_test as ui  # noqa: E402  (다리 스텁을 그대로 쓴다)

ROOT = pathlib.Path(__file__).resolve().parents[1]
SHOTS = ROOT / "shots"


def main():
    SHOTS.mkdir(exist_ok=True)
    state = json.loads((ROOT / "preview_states.json").read_text(encoding="utf-8"))["main"]
    parsed = json.loads((ROOT / "preview_parsed.json").read_text(encoding="utf-8"))

    written = []
    with sync_playwright() as p:
        browser = p.chromium.launch()
        page = browser.new_page(viewport={"width": 412, "height": 915}, device_scale_factor=2)
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.add_init_script(ui.make_stub(ui.STUB, state, parsed))
        page.goto((ROOT / "app" / "src" / "main" / "assets" / "www" / "index.html").as_uri())
        page.wait_for_selector(".total-amount")
        page.wait_for_timeout(300)

        # 1) 도구 카드
        card = page.locator("[data-act='pdfSheet']")
        card.scroll_into_view_if_needed()
        page.wait_for_timeout(200)
        out = SHOTS / "pdf_tool.png"
        page.screenshot(path=str(out))
        written.append(out)

        # 2) 시트 — 여행 기간 전체
        card.click()
        page.wait_for_timeout(400)
        out = SHOTS / "pdf_sheet.png"
        page.screenshot(path=str(out))
        written.append(out)

        # 3) 시트 — 하루만 + 사진 포함
        page.click("[data-act='pdfScope'][data-scope='day']")
        page.wait_for_timeout(250)
        page.select_option("#pdfDate", "2026-11-30")
        page.wait_for_timeout(200)
        page.check("#pdfPhotos")
        page.wait_for_timeout(250)
        out = SHOTS / "pdf_sheet_day.png"
        page.screenshot(path=str(out))
        written.append(out)

        # 4) 만든 결과
        page.click("[data-act='pdfMake']")
        page.wait_for_timeout(500)
        out = SHOTS / "pdf_result.png"
        page.screenshot(path=str(out))
        written.append(out)

        calls = page.evaluate("window.__calls")
        browser.close()

    problems = []
    if errors:
        problems.append(f"화면 오류: {errors[:3]}")
    pdf_calls = [c for c in calls if c[0] == "createPdf"]
    if not pdf_calls:
        problems.append("createPdf 가 호출되지 않았습니다")
    elif pdf_calls[-1][1] != "2026-11-30" or pdf_calls[-1][2] is not True:
        problems.append(f"createPdf 인자 확인 실패: {pdf_calls[-1]}")

    for path in written:
        print(f"{path.name}  {path.stat().st_size // 1024}KB  {path}")
    for problem in problems:
        print("[FAIL] " + problem)
    print("모두 통과" if not problems else "문제 있음")
    return 0 if not problems else 1


if __name__ == "__main__":
    sys.exit(main())
