"""Generates app/src/main/java/com/owlex/ai/ui/theme/Iconsax.kt from iconsax SVGs.

Usage:
    git clone --depth 1 https://github.com/rendinjast/iconsax-react
    python tools/gen_iconsax.py path/to/iconsax-react/icons

To add an icon, add a line to ICONS (Kotlin name, style folder, svg file name) and run again.
"""
import re
import sys
from pathlib import Path

ICONS = [
    ("Menu", "Linear", "hamburger-menu"),
    ("Sound", "Linear", "sound"),
    ("Add", "Linear", "add"),
    ("Microphone", "Linear", "microphone-2"),
    ("Search", "Linear", "search-normal-1"),
    ("Home", "Linear", "home-2"),
    ("HomeBold", "Bold", "home-2"),
    ("Emoji", "Linear", "happyemoji"),
    ("EmojiBold", "Bold", "happyemoji"),
    ("Apps", "Linear", "menu"),
    ("AppsBold", "Bold", "menu"),
    ("Setting", "Linear", "setting-2"),
    ("ArrowLeft", "Linear", "arrow-left-2"),
    ("ArrowRight", "Linear", "arrow-right-3"),
    ("ArrowUp", "Linear", "arrow-up"),
    ("ChevronDown", "Linear", "arrow-down-2"),
    ("Terminal", "Linear", "code-1"),
    ("Code", "Linear", "code"),
    ("Folder", "Linear", "folder-2"),
    ("Hierarchy", "Linear", "hierarchy"),
    ("Plugin", "Linear", "element-plus"),
    ("Global", "Linear", "global"),
    ("Lock", "Linear", "lock"),
    ("Camera", "Linear", "camera"),
    ("Gallery", "Linear", "gallery"),
    ("DocumentUpload", "Linear", "document-upload"),
    ("ArrowDown", "Linear", "arrow-down"),
    ("CloseCircle", "Linear", "close-circle"),
    ("CloseCircleBold", "Bold", "close-circle"),
    ("Danger", "Linear", "danger"),
    ("DangerBold", "Bold", "danger"),
    ("TaskSquare", "Linear", "task-square"),
    ("VolumeHigh", "Linear", "volume-high"),
    ("VolumeSlash", "Linear", "volume-slash"),
    ("TextIcon", "Linear", "text"),
    ("Sun", "Linear", "sun-1"),
    ("Moon", "Linear", "moon"),
    ("Mobile", "Linear", "mobile"),
    ("TickCircleBold", "Bold", "tick-circle"),
    ("InfoCircle", "Linear", "info-circle"),
    ("Bookmark", "Linear", "bookmark"),
    ("DirectUp", "Linear", "direct-up"),
    ("Pause", "Linear", "pause"),
    ("Play", "Linear", "play"),
    ("Export", "Linear", "export"),
    ("Cpu", "Linear", "cpu"),
    ("Question", "Linear", "message-question"),
    ("StopBold", "Bold", "stop"),
    ("MessageText", "Linear", "message-text"),
    ("Ram", "Linear", "ram"),
    ("Driver", "Linear", "driver"),
    ("Lamp", "Linear", "lamp-on"),
    ("Document", "Linear", "document-text"),
    ("Import", "Linear", "import"),
    ("Copy", "Linear", "copy"),
    ("Refresh", "Linear", "refresh"),
    ("Trash", "Linear", "trash"),
    ("ColorSwatch", "Linear", "color-swatch"),
    ("MagicStar", "Linear", "magic-star"),
    ("Music", "Linear", "music"),
    ("VideoPlay", "Linear", "video-play"),
    ("Box", "Linear", "box"),
    ("DocumentCode", "Linear", "document-code"),
    ("Edit", "Linear", "edit-2"),
    ("Share", "Linear", "share"),
    ("FolderAdd", "Linear", "folder-add"),
    ("NoteAdd", "Linear", "note-add"),
    ("ImageIcon", "Linear", "image"),
    ("TextBlock", "Linear", "text-block"),
    ("Sort", "Linear", "sort"),
    ("Link", "Linear", "link-2"),
    ("FolderOpen", "Linear", "folder-open"),
    ("Eye", "Linear", "eye"),
    ("Translate", "Linear", "translate"),
    ("Receive", "Linear", "receive-square"),
]

ATTR = re.compile(r'([\w-]+)="([^"]*)"')


def find(root: Path, style: str, name: str) -> Path:
    matches = list((root / style).rglob(f"{name}.svg"))
    if len(matches) != 1:
        sys.exit(f"{style}/{name}.svg: found {len(matches)} files")
    return matches[0]


def kotlin_path(attrs: dict) -> str:
    fill = attrs.get("fill", "none") != "none"
    stroke = attrs.get("stroke", "none") != "none"
    args = [f'"{attrs["d"]}"']
    if fill:
        args.append("fill = true")
    if stroke:
        args.append("stroke = true")
        if attrs.get("stroke-width", "1.5") != "1.5":
            args.append(f'width = {attrs["stroke-width"]}f')
        if attrs.get("stroke-linecap") == "round":
            args.append("round = true")
    if attrs.get("fill-rule") == "evenodd":
        args.append("evenOdd = true")
    if "opacity" in attrs:
        args.append(f'alpha = {attrs["opacity"]}f')
    return "p(" + ", ".join(args) + ")"


def main() -> None:
    root = Path(sys.argv[1])
    out = Path(__file__).resolve().parent.parent / "app/src/main/java/com/owlex/ai/ui/theme/Iconsax.kt"
    entries = []
    for kotlin_name, style, file_name in ICONS:
        svg = find(root, style, file_name).read_text(encoding="utf-8")
        if re.search(r"<(circle|rect|line|polyline|polygon|ellipse)\b", svg):
            sys.exit(f"{file_name}: only <path> elements are supported")
        paths = [dict(ATTR.findall(m)) for m in re.findall(r"<path\b([^>]*)/?>", svg)]
        body = ",\n            ".join(kotlin_path(a) for a in paths)
        entries.append(
            f"    /** iconsax {style.lower()} `{file_name}` */\n"
            f'    val {kotlin_name}: ImageVector by lazy {{\n'
            f'        icon(\n            "{kotlin_name}",\n            {body}\n        )\n    }}\n'
        )

    out.write_text(HEADER + "\n".join(entries) + "}\n", encoding="utf-8")
    print(f"Wrote {len(entries)} icons to {out}")


HEADER = '''package com.owlex.ai.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

// GENERATED by tools/gen_iconsax.py from iconsax (https://github.com/rendinjast/iconsax-react,
// MIT license, see ICONSAX_LICENSE.txt). Do not edit by hand: change the script and run it.

/** Iconsax icons. Draw them with Icon(…, tint = …): every path takes the tint. */
object Iconsax {
    private class P(
        val d: String,
        val fill: Boolean = false,
        val stroke: Boolean = false,
        val width: Float = 1.5f,
        val round: Boolean = false,
        val evenOdd: Boolean = false,
        val alpha: Float = 1f
    )

    private fun p(
        d: String,
        fill: Boolean = false,
        stroke: Boolean = false,
        width: Float = 1.5f,
        round: Boolean = false,
        evenOdd: Boolean = false,
        alpha: Float = 1f
    ) = P(d, fill, stroke, width, round, evenOdd, alpha)

    private fun icon(name: String, vararg paths: P): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach {
                addPath(
                    pathData = addPathNodes(it.d),
                    pathFillType = if (it.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
                    fill = if (it.fill) SolidColor(Color.Black) else null,
                    fillAlpha = it.alpha,
                    stroke = if (it.stroke) SolidColor(Color.Black) else null,
                    strokeAlpha = it.alpha,
                    strokeLineWidth = it.width,
                    strokeLineCap = if (it.round) StrokeCap.Round else StrokeCap.Butt,
                    strokeLineJoin = StrokeJoin.Round,
                    strokeLineMiter = 10f
                )
            }
        }.build()

'''

if __name__ == "__main__":
    main()
