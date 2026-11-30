#!/usr/bin/env python3
"""여행비 정산기 런처 아이콘을 만든다 (비행기 + 더하기 느낌의 단순 도형)."""
import pathlib
from PIL import Image, ImageDraw

ROOT = pathlib.Path(__file__).resolve().parents[1]
RES = ROOT / "app" / "src" / "main" / "res"

NAVY = (15, 46, 76, 255)
BLUE = (29, 111, 224, 255)
WHITE = (255, 255, 255, 255)
SHADE = (196, 219, 250, 255)


def plane(draw, size, ox, oy, scale, color=WHITE, shade=SHADE):
    """(ox,oy) 기준 0~1 좌표의 종이비행기를 그린다."""
    def p(x, y):
        return (ox + x * size * scale, oy + y * size * scale)

    draw.polygon([p(0.08, 0.58), p(0.92, 0.10), p(0.56, 0.90), p(0.47, 0.60)], fill=color)
    draw.polygon([p(0.47, 0.60), p(0.56, 0.90), p(0.30, 0.68)], fill=shade)


def foreground(size=432):
    ss = 4
    img = Image.new("RGBA", (size * ss, size * ss), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    # adaptive icon 안전 영역(가운데 66/108) 안에 들어가게 조금 작게 그린다
    plane(d, size * ss, size * ss * 0.20, size * ss * 0.18, 0.62)
    return img.resize((size, size), Image.LANCZOS)


def legacy(size):
    ss = 4
    img = Image.new("RGBA", (size * ss, size * ss), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    r = int(size * ss * 0.22)
    d.rounded_rectangle([0, 0, size * ss - 1, size * ss - 1], radius=r, fill=NAVY)
    plane(d, size * ss, size * ss * 0.17, size * ss * 0.16, 0.66)
    return img.resize((size, size), Image.LANCZOS)


def round_icon(size):
    ss = 4
    img = Image.new("RGBA", (size * ss, size * ss), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.ellipse([0, 0, size * ss - 1, size * ss - 1], fill=NAVY)
    plane(d, size * ss, size * ss * 0.20, size * ss * 0.18, 0.62)
    return img.resize((size, size), Image.LANCZOS)


def main():
    (RES / "drawable").mkdir(parents=True, exist_ok=True)
    foreground().save(RES / "drawable" / "ic_launcher_foreground.png")
    for folder, px in (
        ("mipmap-mdpi", 48),
        ("mipmap-hdpi", 72),
        ("mipmap-xhdpi", 96),
        ("mipmap-xxhdpi", 144),
        ("mipmap-xxxhdpi", 192),
    ):
        out = RES / folder
        out.mkdir(parents=True, exist_ok=True)
        legacy(px).save(out / "ic_launcher.png")
        round_icon(px).save(out / "ic_launcher_round.png")
    # 미리보기용 큰 그림
    legacy(512).save(ROOT / "assets_src_icon.png")
    print("icons written")


if __name__ == "__main__":
    main()
