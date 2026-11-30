#!/usr/bin/env python3
"""미리보기용 예시 이미지 2장을 만든다(실제 영수증·여행 사진이 아닌 가짜 예시)."""
import pathlib
from PIL import Image, ImageDraw, ImageFont

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / "app" / "src" / "main" / "assets" / "www" / "img"
OUT.mkdir(parents=True, exist_ok=True)

FONT = "/usr/share/fonts/pickle-hwp/NotoSansCJKkr-Regular.otf"


def font(size):
    try:
        return ImageFont.truetype(FONT, size)
    except Exception:
        return ImageFont.load_default()


def receipt():
    """영수증처럼 보이는 예시 이미지(가짜 상호·금액)."""
    W, H = 620, 900
    img = Image.new("RGB", (W, H), (250, 249, 245))
    d = ImageDraw.Draw(img)
    y = 46
    d.text((W // 2, y), "영 수 증", font=font(38), fill=(40, 40, 40), anchor="ma")
    y += 70
    d.text((W // 2, y), "예시 상호 (샘플)", font=font(24), fill=(70, 70, 70), anchor="ma")
    y += 46
    d.line([(48, y), (W - 48, y)], fill=(150, 150, 150), width=2)
    y += 26
    rows = [
        ("제주 흑돼지 2인", "48,000"),
        ("고등어 구이", "22,000"),
        ("된장찌개", "9,000"),
        ("공기밥 2", "2,000"),
    ]
    for name, price in rows:
        d.text((56, y), name, font=font(26), fill=(50, 50, 50))
        d.text((W - 56, y), price, font=font(26), fill=(50, 50, 50), anchor="ra")
        y += 46
    y += 8
    d.line([(48, y), (W - 48, y)], fill=(150, 150, 150), width=2)
    y += 24
    d.text((56, y), "합    계", font=font(30), fill=(30, 30, 30))
    d.text((W - 56, y), "81,000", font=font(30), fill=(30, 30, 30), anchor="ra")
    y += 60
    d.line([(48, y), (W - 48, y)], fill=(200, 200, 200), width=1)
    y += 22
    for line in ("2026-12-01  19:42", "카드 승인 1234-****", "샘플 이미지입니다"):
        d.text((W // 2, y), line, font=font(22), fill=(110, 110, 110), anchor="ma")
        y += 38
    y += 30
    # 바코드 느낌
    x = 90
    import random
    random.seed(7)
    while x < W - 90:
        w = random.choice([2, 3, 5])
        d.rectangle([x, y, x + w, y + 90], fill=(40, 40, 40))
        x += w + random.choice([3, 5, 7])
    img.save(OUT / "sample_receipt.jpg", quality=88)
    return img


def trip_photo():
    """여행 사진 느낌의 그라데이션 예시(바다 + 하늘)."""
    W, H = 900, 640
    img = Image.new("RGB", (W, H))
    d = ImageDraw.Draw(img)
    for y in range(H):
        t = y / H
        if t < 0.52:
            c = (int(120 + 90 * t), int(170 + 60 * t), int(230 + 20 * t))
        else:
            c = (int(30 + 40 * (t - 0.5)), int(140 + 40 * (t - 0.5)), int(170 + 30 * (t - 0.5)))
        d.line([(0, y), (W, y)], fill=c)
    # 해
    d.ellipse([W - 250, 60, W - 130, 180], fill=(255, 236, 170))
    # 모래사장
    d.polygon([(0, 470), (W, 430), (W, H), (0, H)], fill=(236, 214, 170))
    # 파도
    d.line([(0, 470), (W, 432)], fill=(255, 255, 255), width=6)
    d.text((40, H - 70), "샘플 여행 사진", font=font(30), fill=(60, 60, 80))
    img.save(OUT / "sample_trip.jpg", quality=88)
    return img


if __name__ == "__main__":
    receipt()
    trip_photo()
    print("sample images written to", OUT)
