#!/usr/bin/env python3
"""정산 PDF 견본을 A4 종이에 옮겨 그린다.

배치 계산은 앱과 같은 코틀린 코드(PdfLayout)가 하고, 그 결과(pdf_sample_*.json)의
그리기 명령을 여기서 A4 HTML 로 그대로 옮겨 그린다. 그래서 견본의 쪽 나눔·표 줄·
사진 칸은 실제 앱이 만드는 PDF 와 같다(글꼴만 여기 있는 Noto Sans CJK).

    ./gradlew testDebugUnitTest --tests '*PdfSampleFixtureTest'   # JSON 만들기
    python3 tools/pdf_preview.py                                  # PNG + PDF 만들기

결과:
    shots/pdf_full_p1.png ...  화면 확인용 쪽 이미지
    shots/pdf_day_p1.png
    sample/*.pdf               실제 PDF 견본 (A4, 같은 배치)
"""
import base64
import html
import json
import pathlib
import sys

from playwright.sync_api import sync_playwright

ROOT = pathlib.Path(__file__).resolve().parents[1]
IMG = ROOT / "app" / "src" / "main" / "assets" / "www" / "img"
SHOTS = ROOT / "shots"
SAMPLES = ROOT / "sample"

FIXTURES = {
    "full": ("pdf_sample_full.json", "여행비정산_제주여행_전체_견본.pdf"),
    "day": ("pdf_sample_day.json", "여행비정산_제주여행_하루_견본.pdf"),
}

CSS = """
* { margin: 0; padding: 0; box-sizing: border-box; }
html, body { background: #fff; }
.page { position: relative; width: %(w).2fpt; height: %(h).2fpt; overflow: hidden;
        background: #fff; page-break-after: always; }
.page:last-child { page-break-after: auto; }
.t { position: absolute; font-family: "Noto Sans CJK KR", "Noto Sans KR", sans-serif;
     white-space: pre; line-height: 1; }
.l { position: absolute; }
.r { position: absolute; }
.img { position: absolute; object-fit: contain; background: #fff; }
@page { size: %(w).2fpt %(h).2fpt; margin: 0; }
"""


_CACHE = {}


def data_uri(name):
    """사진을 HTML 안에 base64 로 넣는다(페이지 출처가 about:blank 라 file:// 를 못 읽는다)."""
    if name not in _CACHE:
        path = IMG / name
        raw = path.read_bytes()
        mime = "image/png" if path.suffix.lower() == ".png" else "image/jpeg"
        _CACHE[name] = f"data:{mime};base64," + base64.b64encode(raw).decode("ascii")
    return _CACHE[name]


def esc(text):
    return html.escape(text, quote=False)


def op_html(op):
    kind = op["t"]
    if kind == "text":
        top = op["y"] - op["size"] * 0.82
        weight = 700 if op["bold"] else 400
        return (f'<div class="t" style="left:{op["x"]:.2f}pt;top:{top:.2f}pt;'
                f'font-size:{op["size"]:.2f}pt;font-weight:{weight};color:{op["color"]}">{esc(op["text"])}</div>')
    if kind == "line":
        x1, y1, x2, y2, w = op["x1"], op["y1"], op["x2"], op["y2"], max(0.4, op["w"])
        if abs(x1 - x2) >= abs(y1 - y2):
            return (f'<div class="l" style="left:{min(x1, x2):.2f}pt;top:{y1 - w / 2:.2f}pt;'
                    f'width:{abs(x2 - x1):.2f}pt;height:{w:.2f}pt;background:{op["color"]}"></div>')
        return (f'<div class="l" style="left:{x1 - w / 2:.2f}pt;top:{min(y1, y2):.2f}pt;'
                f'width:{w:.2f}pt;height:{abs(y2 - y1):.2f}pt;background:{op["color"]}"></div>')
    if kind == "rect":
        border = f'border:0.6pt solid {op["stroke"]};' if op.get("stroke") else ""
        return (f'<div class="r" style="left:{op["x"]:.2f}pt;top:{op["y"]:.2f}pt;'
                f'width:{op["w"]:.2f}pt;height:{op["h"]:.2f}pt;background:{op["fill"]};'
                f'border-radius:{op["radius"]:.2f}pt;{border}"></div>')
    if kind == "image":
        src = data_uri(op["name"])
        return (f'<img class="img" src="{src}" style="left:{op["x"]:.2f}pt;top:{op["y"]:.2f}pt;'
                f'width:{op["w"]:.2f}pt;height:{op["h"]:.2f}pt">')
    raise ValueError(kind)


def doc_html(doc):
    css = CSS % {"w": doc["width"], "h": doc["height"]}
    pages = "".join('<section class="page">' + "".join(op_html(op) for op in page) + "</section>"
                    for page in doc["pages"])
    return f"<!doctype html><html lang='ko'><head><meta charset='utf-8'><style>{css}</style></head><body>{pages}</body></html>"


def audit(doc):
    """쪽 밖으로 나간 그리기 명령이 있는지 확인한다."""
    problems = []
    for pno, page in enumerate(doc["pages"], start=1):
        for op in page:
            kind = op["t"]
            boxes = []
            if kind == "text":
                boxes.append((op["x"], op["y"] - op["size"], op["x"], op["y"]))
            elif kind == "line":
                boxes.append((min(op["x1"], op["x2"]), min(op["y1"], op["y2"]),
                              max(op["x1"], op["x2"]), max(op["y1"], op["y2"])))
            elif kind in ("rect", "image"):
                boxes.append((op["x"], op["y"], op["x"] + op["w"], op["y"] + op["h"]))
            for (x1, y1, x2, y2) in boxes:
                if x1 < 0 or y1 < 0 or x2 > doc["width"] + 0.5 or y2 > doc["height"] + 0.5:
                    problems.append(f"{pno}쪽 {kind} 이 종이 밖: {(x1, y1, x2, y2)}")
    return problems


def main():
    SHOTS.mkdir(exist_ok=True)
    SAMPLES.mkdir(exist_ok=True)
    failed = False
    with sync_playwright() as p:
        browser = p.chromium.launch()
        for key, (fixture, pdf_name) in FIXTURES.items():
            path = ROOT / fixture
            if not path.exists():
                print(f"[FAIL] {fixture} 가 없습니다 — 먼저 PdfSampleFixtureTest 를 실행하세요")
                return 1
            doc = json.loads(path.read_text(encoding="utf-8"))
            problems = audit(doc)
            for problem in problems:
                print("[FAIL] " + problem)
            failed = failed or bool(problems)

            page = browser.new_page(viewport={"width": round(doc["width"] * 4 / 3), "height": round(doc["height"] * 4 / 3)},
                                    device_scale_factor=2)
            errors = []
            page.on("console", lambda m: errors.append(m.text) if m.type == "error" else None)
            page.on("pageerror", lambda e: errors.append(str(e)))
            page.set_content(doc_html(doc), wait_until="load")
            page.wait_for_timeout(300)

            shots = []
            for index, _ in enumerate(doc["pages"], start=1):
                page.evaluate("""(i) => {
                    document.querySelectorAll('.page').forEach((el, n) => {
                        el.style.display = (n === i - 1) ? 'block' : 'none';
                    });
                }""", index)
                page.wait_for_timeout(120)
                out = SHOTS / f"pdf_{key}_p{index}.png"
                page.screenshot(path=str(out))
                shots.append(out)

            page.evaluate("""() => {
                document.querySelectorAll('.page').forEach(el => { el.style.display = 'block'; });
            }""")
            pdf_path = SAMPLES / pdf_name
            page.pdf(path=str(pdf_path), width=f"{doc['width'] / 72:.4f}in", height=f"{doc['height'] / 72:.4f}in",
                     print_background=True, margin={"top": "0", "bottom": "0", "left": "0", "right": "0"})
            page.close()

            if errors:
                print(f"[FAIL] {key} 화면 오류: {errors[:3]}")
                failed = True
            sizes = ", ".join(f"{s.name} {s.stat().st_size // 1024}KB" for s in shots)
            print(f"[ OK ] {key}: {len(doc['pages'])}쪽 · {pdf_path.name} {pdf_path.stat().st_size // 1024}KB · {sizes}")
            print(f"        PDF: {pdf_path}")
        browser.close()

    print("모두 통과" if not failed else "문제 있음")
    return 0 if not failed else 1


if __name__ == "__main__":
    sys.exit(main())
