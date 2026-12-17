#!/usr/bin/env python3
"""Compose the 3-device (Android, Desktop, iOS) animated README hero from captured MP4s.

Expects `mise run capture -- readme` and `mise run capture -- readme-mobile` to have run first.
Requires `ffmpeg`, `img2webp`, and `Pillow` (`pip install pillow`).
"""

from __future__ import annotations

import argparse
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

SCALE = 2
WIDTH = 980 * SCALE
HEIGHT = 548 * SCALE
FPS = 20
FRAME_DELAY_MS = 1000 // FPS
ANDROID_FRAME_SHIFT = 56
IOS_FRAME_SHIFT = 140
POSTER_FRAME_INDEX = 88


def load_font(
    size: int, *, bold: bool = False
) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        "/System/Library/Fonts/SFNS.ttf",
        "/System/Library/Fonts/Supplemental/Arial Bold.ttf"
        if bold
        else "/System/Library/Fonts/Supplemental/Arial.ttf",
        "/System/Library/Fonts/Helvetica.ttc",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
        if bold
        else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    ]
    for path in candidates:
        if Path(path).exists():
            try:
                return ImageFont.truetype(path, size)
            except OSError:
                continue
    return ImageFont.load_default()


def rounded_mask(width: int, height: int, radius: int) -> Image.Image:
    mask = Image.new("L", (width, height), 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, width - 1, height - 1), radius=radius, fill=255
    )
    return mask


def add_drop_shadow(
    canvas: Image.Image,
    box: tuple[int, int, int, int],
    radius: int,
    blur: int,
    offset_y: int,
    alpha: int,
) -> None:
    x0, y0, x1, y1 = box
    shadow = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle(
        (x0, y0 + offset_y, x1, y1 + offset_y),
        radius=radius,
        fill=(10, 14, 24, alpha),
    )
    canvas.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(blur)))


def fit_cover(image: Image.Image, target_w: int, target_h: int) -> Image.Image:
    rgba = image.convert("RGBA")
    if rgba.size == (target_w, target_h):
        return rgba
    scale = max(target_w / rgba.width, target_h / rgba.height)
    resized = rgba.resize(
        (round(rgba.width * scale), round(rgba.height * scale)),
        Image.Resampling.LANCZOS,
    )
    ox = (resized.width - target_w) // 2
    oy = (resized.height - target_h) // 2
    return resized.crop((ox, oy, ox + target_w, oy + target_h))


def build_phone_overlay(
    screen_w: int,
    screen_h: int,
    platform: str,
    title: str,
    subtitle: str,
    accent: tuple[int, int, int, int],
    badge_bg: tuple[int, int, int, int],
) -> Image.Image:
    overlay = Image.new("RGBA", (screen_w, screen_h), (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)
    if platform == "android":
        cr = 4.8 * SCALE
        cx, cy = screen_w // 2, 12 * SCALE
        draw.ellipse((cx - cr, cy - cr, cx + cr, cy + cr), fill=(18, 19, 24, 255))
        draw.ellipse(
            (cx - 1.5 * SCALE, cy - 1.5 * SCALE, cx + 1.5 * SCALE, cy + 1.5 * SCALE),
            fill=(48, 56, 76, 180),
        )
    else:
        island_w, island_h = 46 * SCALE, 12.5 * SCALE
        draw.rounded_rectangle(
            (
                (screen_w - island_w) // 2,
                7.5 * SCALE,
                (screen_w + island_w) // 2,
                7.5 * SCALE + island_h,
            ),
            radius=island_h / 2,
            fill=(18, 19, 23, 255),
        )

    margin, card_h = 9 * SCALE, 36 * SCALE
    card_y1 = screen_h - 15 * SCALE
    card_y0 = card_y1 - card_h
    card_shadow = Image.new("RGBA", (screen_w, screen_h), (0, 0, 0, 0))
    ImageDraw.Draw(card_shadow).rounded_rectangle(
        (margin, card_y0 + 2 * SCALE, screen_w - margin, card_y1 + 2 * SCALE),
        radius=14 * SCALE,
        fill=(15, 23, 42, 42),
    )
    overlay.alpha_composite(card_shadow.filter(ImageFilter.GaussianBlur(4.5 * SCALE)))

    draw = ImageDraw.Draw(overlay)
    card_bg = (247, 242, 250, 245) if platform == "android" else (255, 255, 255, 238)
    draw.rounded_rectangle(
        (margin, card_y0, screen_w - margin, card_y1),
        radius=14 * SCALE,
        fill=card_bg,
        outline=(202, 196, 208, 155),
        width=SCALE,
    )

    icon_r = 10 * SCALE
    icon_cx = margin + 17 * SCALE
    icon_cy = (card_y0 + card_y1) // 2
    draw.ellipse(
        (icon_cx - icon_r, icon_cy - icon_r, icon_cx + icon_r, icon_cy + icon_r),
        fill=badge_bg,
    )
    draw.ellipse(
        (
            icon_cx - 3.6 * SCALE,
            icon_cy - 3.6 * SCALE,
            icon_cx + 3.6 * SCALE,
            icon_cy + 3.6 * SCALE,
        ),
        fill=accent,
    )

    title_font = load_font(int(9.5 * SCALE), bold=True)
    sub_font = load_font(8 * SCALE, bold=False)
    text_x = icon_cx + 15 * SCALE
    draw.text(
        (text_x, card_y0 + 6.5 * SCALE), title, fill=(29, 27, 32, 255), font=title_font
    )
    draw.text(
        (text_x, card_y0 + 19 * SCALE), subtitle, fill=(73, 69, 79, 235), font=sub_font
    )

    bar_w, bar_h = (
        (52 * SCALE, 3 * SCALE) if platform == "android" else (58 * SCALE, 3.4 * SCALE)
    )
    draw.rounded_rectangle(
        (
            (screen_w - bar_w) // 2,
            screen_h - 7.5 * SCALE,
            (screen_w + bar_w) // 2,
            screen_h - 7.5 * SCALE + bar_h,
        ),
        radius=2 * SCALE,
        fill=(28, 30, 38, 105),
    )
    return overlay


def build_phone_overlay_set(
    screen_w: int, screen_h: int, platform: str
) -> dict[str, Image.Image]:
    return {
        "globe": build_phone_overlay(
            screen_w,
            screen_h,
            platform,
            "3D Globe",
            "Gouache · Vector",
            (25, 103, 210, 255),
            (211, 227, 253, 255),
        ),
        "seattle": build_phone_overlay(
            screen_w,
            screen_h,
            platform,
            "Live Ferry",
            "Elliott Bay · 18 kt",
            (0, 110, 74, 255),
            (210, 240, 226, 255),
        ),
        "matterhorn": build_phone_overlay(
            screen_w,
            screen_h,
            platform,
            "Hörnliweg",
            "3D Terrain · 3260 m",
            (196, 61, 14, 255),
            (255, 219, 205, 255),
        ),
    }


def scene_for_frame(index: int) -> str:
    seconds = index / FPS
    if seconds < 2.2 or seconds >= 8.3:
        return "globe"
    if seconds < 5.3:
        return "seattle"
    return "matterhorn"


def extract_frames(video: Path, pattern: Path, size: str) -> list[Path]:
    subprocess.run(
        [
            "ffmpeg",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-i",
            str(video),
            "-vf",
            f"fps={FPS},scale={size}:flags=lanczos",
            str(pattern),
        ],
        check=True,
    )
    return sorted(pattern.parent.glob(pattern.name.replace("%04d", "*")))


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Compose the 3-device animated README hero."
    )
    parser.add_argument(
        "--desktop", type=Path, default=Path("build/capture/readme/readme.mp4")
    )
    parser.add_argument(
        "--mobile",
        type=Path,
        default=Path("build/capture/readme-mobile/readme-mobile.mp4"),
    )
    parser.add_argument(
        "--out-webp",
        type=Path,
        default=Path("build/capture/readme/readme-devices.webp"),
    )
    parser.add_argument(
        "--out-poster",
        type=Path,
        default=Path("build/capture/readme/readme-devices-poster.png"),
    )
    parser.add_argument("--quality", type=int, default=76)
    args = parser.parse_args()

    # Center-back desktop window (16:9 viewport + 28px titlebar)
    dx0 = ((980 - 704) // 2) * SCALE
    dy0 = 24 * SCALE
    dw, title_h, map_h = 704 * SCALE, 28 * SCALE, 396 * SCALE
    dh = title_h + map_h
    dx1, dy1, dr = dx0 + dw, dy0 + dh, 13 * SCALE

    # Left-foreground Android (Pixel punch-hole) and right-foreground iOS (Dynamic Island)
    pw, ph = 190 * SCALE, 396 * SCALE
    bezel = 6 * SCALE
    ax0, ay0 = 28 * SCALE, 96 * SCALE
    ax1, ay1, ar = ax0 + pw, ay0 + ph, 26 * SCALE
    ix0, iy0 = (980 - 28 - 190) * SCALE, 96 * SCALE
    ix1, iy1, ir = ix0 + pw, iy0 + ph, 30 * SCALE
    sw, sh = pw - 2 * bezel, ph - 2 * bezel

    win_mask = rounded_mask(dw, dh, dr)
    android_mask = rounded_mask(sw, sh, ar - bezel)
    ios_mask = rounded_mask(sw, sh, ir - bezel)

    # Precomputed static layers (drop shadows, desktop titlebar + M3 zoom pill, phone bezels)
    bg_shadow = Image.new("RGBA", (WIDTH, HEIGHT), (0, 0, 0, 0))
    add_drop_shadow(
        bg_shadow,
        (dx0, dy0, dx1, dy1),
        dr,
        blur=14 * SCALE,
        offset_y=8 * SCALE,
        alpha=36,
    )
    add_drop_shadow(
        bg_shadow,
        (dx0, dy0, dx1, dy1),
        dr,
        blur=4 * SCALE,
        offset_y=2 * SCALE,
        alpha=22,
    )

    desk_chrome = Image.new("RGBA", (dw, dh), (0, 0, 0, 0))
    wd = ImageDraw.Draw(desk_chrome)
    wd.rectangle((0, 0, dw, title_h), fill=(244, 243, 248, 255))
    wd.line((0, title_h - 1, dw, title_h - 1), fill=(216, 214, 224, 255), width=SCALE)
    dot_y, dot_r = title_h // 2, 4.2 * SCALE
    for idx, col in enumerate(
        [(255, 95, 87, 235), (254, 188, 46, 235), (40, 200, 64, 235)]
    ):
        cx = int((16 + idx * 16) * SCALE)
        wd.ellipse((cx - dot_r, dot_y - dot_r, cx + dot_r, dot_y + dot_r), fill=col)
    title_font = load_font(11 * SCALE)
    tb = wd.textbbox((0, 0), "MapLibre Compose", font=title_font)
    wd.text(
        ((dw - (tb[2] - tb[0])) // 2, (title_h - (tb[3] - tb[1])) // 2 - SCALE),
        "MapLibre Compose",
        fill=(72, 70, 82, 235),
        font=title_font,
    )

    m3_x1 = dw - 14 * SCALE
    m3_x0 = m3_x1 - 58 * SCALE
    m3_y0 = title_h + 11 * SCALE
    m3_y1 = m3_y0 + 28 * SCALE
    ctrl_shadow = Image.new("RGBA", (dw, dh), (0, 0, 0, 0))
    ImageDraw.Draw(ctrl_shadow).rounded_rectangle(
        (m3_x0, m3_y0 + 2 * SCALE, m3_x1, m3_y1 + 2 * SCALE),
        radius=14 * SCALE,
        fill=(15, 23, 42, 38),
    )
    desk_chrome.alpha_composite(ctrl_shadow.filter(ImageFilter.GaussianBlur(4 * SCALE)))
    wd = ImageDraw.Draw(desk_chrome)
    wd.rounded_rectangle(
        (m3_x0, m3_y0, m3_x1, m3_y1),
        radius=14 * SCALE,
        fill=(255, 251, 254, 242),
        outline=(202, 196, 208, 170),
        width=SCALE,
    )
    mid_x = (m3_x0 + m3_x1) // 2
    wd.line(
        (mid_x, m3_y0 + 6 * SCALE, mid_x, m3_y1 - 6 * SCALE),
        fill=(224, 220, 230, 220),
        width=SCALE,
    )
    cy_c, arm = (m3_y0 + m3_y1) // 2, 4.2 * SCALE
    cx_minus, cx_plus = (m3_x0 + mid_x) // 2, (mid_x + m3_x1) // 2
    stroke = int(1.6 * SCALE)
    wd.line(
        (cx_minus - arm, cy_c, cx_minus + arm, cy_c),
        fill=(52, 50, 62, 240),
        width=stroke,
    )
    wd.line(
        (cx_plus - arm, cy_c, cx_plus + arm, cy_c), fill=(52, 50, 62, 240), width=stroke
    )
    wd.line(
        (cx_plus, cy_c - arm, cx_plus, cy_c + arm), fill=(52, 50, 62, 240), width=stroke
    )

    mid_chrome = Image.new("RGBA", (WIDTH, HEIGHT), (0, 0, 0, 0))
    cd = ImageDraw.Draw(mid_chrome)
    cd.rounded_rectangle(
        (dx0, dy0, dx1 - 1, dy1 - 1),
        radius=dr,
        outline=(120, 128, 145, 92),
        width=SCALE,
    )

    for box, radius, has_buttons in [
        ((ax0, ay0, ax1, ay1), ar, True),
        ((ix0, iy0, ix1, iy1), ir, False),
    ]:
        x0, y0, x1, y1 = box
        add_drop_shadow(
            mid_chrome, box, radius, blur=14 * SCALE, offset_y=8 * SCALE, alpha=58
        )
        add_drop_shadow(
            mid_chrome, box, radius, blur=4 * SCALE, offset_y=2 * SCALE, alpha=34
        )
        cd = ImageDraw.Draw(mid_chrome)
        if has_buttons:
            cd.rounded_rectangle(
                (x1 - SCALE, y0 + 82 * SCALE, x1 + 2 * SCALE, y0 + 110 * SCALE),
                radius=SCALE,
                fill=(42, 45, 52, 255),
            )
            cd.rounded_rectangle(
                (x1 - SCALE, y0 + 122 * SCALE, x1 + 2 * SCALE, y0 + 168 * SCALE),
                radius=SCALE,
                fill=(42, 45, 52, 255),
            )
        cd.rounded_rectangle(box, radius=radius, fill=(27, 29, 34, 255))
        cd.rounded_rectangle(
            (x0, y0, x1 - 1, y1 - 1),
            radius=radius,
            outline=(116, 121, 135, 155),
            width=SCALE,
        )
        cd.rounded_rectangle(
            (x0 + 2 * SCALE, y0 + 2 * SCALE, x1 - 2 * SCALE - 1, y1 - 2 * SCALE - 1),
            radius=radius - 2 * SCALE,
            outline=(16, 17, 20, 255),
            width=SCALE,
        )

    android_overlays = build_phone_overlay_set(sw, sh, "android")
    ios_overlays = build_phone_overlay_set(sw, sh, "ios")

    with tempfile.TemporaryDirectory(prefix="readme-hero-") as tmp:
        tmp_dir = Path(tmp)
        desktop_frames = extract_frames(
            args.desktop, tmp_dir / "d_%04d.png", f"{dw}:{map_h}"
        )
        mobile_frames = extract_frames(
            args.mobile, tmp_dir / "m_%04d.png", f"{sw}:{sh}"
        )
        count = min(len(desktop_frames), len(mobile_frames))
        if count == 0:
            raise SystemExit("No frames extracted from input MP4s.")

        args.out_webp.parent.mkdir(parents=True, exist_ok=True)
        args.out_poster.parent.mkdir(parents=True, exist_ok=True)
        poster_index = min(POSTER_FRAME_INDEX, count - 1)

        def render_frame(idx: int) -> Path:
            a_idx = (idx + ANDROID_FRAME_SHIFT) % count
            i_idx = (idx + IOS_FRAME_SHIFT) % count
            with (
                Image.open(desktop_frames[idx]) as d_img,
                Image.open(mobile_frames[a_idx]) as a_img,
                Image.open(mobile_frames[i_idx]) as i_img,
            ):
                canvas = bg_shadow.copy()

                window = Image.new("RGBA", (dw, dh), (247, 246, 250, 255))
                window.paste(fit_cover(d_img, dw, map_h), (0, title_h))
                window.alpha_composite(desk_chrome)
                window.putalpha(win_mask)
                canvas.alpha_composite(window, (dx0, dy0))
                canvas.alpha_composite(mid_chrome)

                android_screen = fit_cover(a_img, sw, sh)
                android_screen.alpha_composite(android_overlays[scene_for_frame(a_idx)])
                android_screen.putalpha(android_mask)
                canvas.alpha_composite(android_screen, (ax0 + bezel, ay0 + bezel))

                ios_screen = fit_cover(i_img, sw, sh)
                ios_screen.alpha_composite(ios_overlays[scene_for_frame(i_idx)])
                ios_screen.putalpha(ios_mask)
                canvas.alpha_composite(ios_screen, (ix0 + bezel, iy0 + bezel))

                if idx == poster_index:
                    canvas.save(args.out_poster)

                out_path = tmp_dir / f"out_{idx:04d}.png"
                canvas.resize((880, 492), Image.Resampling.LANCZOS).save(out_path)
                return out_path

        with ThreadPoolExecutor(max_workers=8) as pool:
            out_frames = list(pool.map(render_frame, range(count)))

        subprocess.run(
            [
                "img2webp",
                "-loop",
                "0",
                "-d",
                str(FRAME_DELAY_MS),
                "-lossy",
                "-q",
                str(args.quality),
                "-m",
                "4",
                *[str(p) for p in out_frames],
                "-o",
                str(args.out_webp),
            ],
            check=True,
        )

    print(
        f"Wrote {args.out_poster} and {args.out_webp} ({args.out_webp.stat().st_size:,} bytes)"
    )


if __name__ == "__main__":
    main()
