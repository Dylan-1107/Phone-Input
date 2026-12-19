"""Generate every app icon from the approved 1600x1600 source image.

The source is only scaled and letterboxed; the artwork itself is never redrawn.

Usage: python composeApp/packaging/make_icons.py [source]
"""
import sys
from pathlib import Path
from PIL import Image, ImageOps

ROOT = Path(__file__).resolve().parents[2]
PACKAGING = ROOT / "composeApp" / "packaging"
SOURCE = Path(sys.argv[1]) if len(sys.argv) > 1 else PACKAGING / "icon-source.webp"
ANDROID_RES = ROOT / "composeApp" / "src" / "androidMain" / "res"
COMPOSE_DRAWABLE = ROOT / "composeApp" / "src" / "commonMain" / "composeResources" / "drawable"


def load_source() -> Image.Image:
    image = Image.open(SOURCE).convert("RGBA")
    side = min(image.size)
    if image.size != (side, side):
        left = (image.width - side) // 2
        top = (image.height - side) // 2
        image = image.crop((left, top, left + side, top + side))
    return image


def scaled(source: Image.Image, size: int) -> Image.Image:
    return source.resize((size, size), Image.LANCZOS)


def on_canvas(source: Image.Image, width: int, height: int, icon_size: int) -> Image.Image:
    canvas = Image.new("RGBA", (width, height), (0, 0, 0, 255))
    icon = scaled(source, icon_size)
    canvas.alpha_composite(icon, ((width - icon_size) // 2, (height - icon_size) // 2))
    return canvas


def adaptive_foreground(source: Image.Image, size: int = 432) -> Image.Image:
    # Adaptive icons expose the central 66/108 of the 108dp layer as the safe zone.
    safe = round(size * 66 / 108)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    icon = scaled(source, safe)
    offset = (size - safe) // 2
    canvas.alpha_composite(icon, (offset, offset))
    return canvas


def adaptive_monochrome(source: Image.Image, size: int = 432) -> Image.Image:
    foreground = adaptive_foreground(source, size)
    alpha = ImageOps.grayscale(foreground)
    # 仅保留发光主体，作为 Android 主题图标的单色剪影。
    alpha = alpha.point(lambda value: min(255, value * 2))
    white = Image.new("RGBA", foreground.size, (255, 255, 255, 255))
    white.putalpha(alpha)
    return white


def main() -> None:
    source = load_source()

    # jpackage / Linux / Windows installer icons.
    scaled(source, 512).save(PACKAGING / "icon.png")
    ico_sizes = [256, 128, 64, 48, 32, 24, 16]
    ico_base = scaled(source, 256)
    ico_base.save(PACKAGING / "icon.ico", format="ICO", sizes=[(size, size) for size in ico_sizes])

    # Compose resources: desktop window, tray and in-app brand marks.
    COMPOSE_DRAWABLE.mkdir(parents=True, exist_ok=True)
    scaled(source, 512).save(COMPOSE_DRAWABLE / "app_icon.png")

    # Microsoft Store tiles.
    msix = PACKAGING / "msix" / "Assets"
    msix.mkdir(parents=True, exist_ok=True)
    scaled(source, 150).save(msix / "Square150x150Logo.png")
    scaled(source, 44).save(msix / "Square44x44Logo.png")
    scaled(source, 50).save(msix / "StoreLogo.png")
    on_canvas(source, 310, 150, 150).save(msix / "Wide310x150Logo.png")

    # Android launcher icons: legacy densities plus adaptive foreground/monochrome.
    for density, size in {
        "mdpi": 48,
        "hdpi": 72,
        "xhdpi": 96,
        "xxhdpi": 144,
        "xxxhdpi": 192,
    }.items():
        folder = ANDROID_RES / f"mipmap-{density}"
        folder.mkdir(parents=True, exist_ok=True)
        scaled(source, size).save(folder / "ic_launcher.png")

    drawable = ANDROID_RES / "drawable"
    drawable.mkdir(parents=True, exist_ok=True)
    adaptive_foreground(source).save(drawable / "ic_launcher_foreground.png")
    adaptive_monochrome(source).save(drawable / "ic_launcher_monochrome.png")

    print(f"Generated icons from {SOURCE} ({source.width}x{source.height})")


if __name__ == "__main__":
    main()
