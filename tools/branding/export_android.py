"""Concept A (Sunset Play) + D1 ribbon -> Android VectorDrawables, TV banner, Desktop icons.

Run: python3 tools/branding/export_android.py .   (see README.md)
Transforms are baked into path coordinates (no scaled groups around gradients).
"""
import io
import os
import subprocess
import sys
import tempfile

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from PIL import Image

sys.argv[1:2] or sys.exit("usage: export_android.py <repo-root>")
import render as R  # noqa: E402

REPO = sys.argv[1]
RES = os.path.join(REPO, "app/android/src")
HEADER = ('<?xml version="1.0" encoding="utf-8"?>\n'
          "<!-- Generated from the Telvy icon sources (tools/branding); concept A \"Sunset Play\". -->\n")


def argb(hex_rgb, alpha=1.0):
    return f"#{round(alpha * 255):02X}{hex_rgb.lstrip('#').upper()}"


def _num(v):
    t = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if t == "-0" else t


def glyph_list(text, size, x, baseline, tracking=0.0, anchor="start"):
    """[(path, left, right)] per glyph with baked transforms (one path each keeps lint's VectorPath happy)."""
    f = R.MANROPE
    s = size / f.upm
    total = sum(f.gs[f.cmap[ord(c)]].width for c in text) + tracking * f.upm * (len(text) - 1)
    if anchor == "middle":
        x -= total * s / 2
    out, adv = [], 0.0
    for c in text:
        g = f.cmap[ord(c)]
        pen = SVGPathPen(f.gs, ntos=_num)
        f.gs[g].draw(TransformPen(pen, (s, 0, 0, -s, x + adv * s, baseline)))
        w = f.gs[g].width
        out.append((pen.getCommands(), x + adv * s, x + (adv + w) * s))
        adv += w + tracking * f.upm
    return out


def glyph_paths(text, size, x, baseline, fill, tracking=0.0, anchor="start"):
    return "".join(path(d, fill=fill) for d, _, _ in glyph_list(text, size, x, baseline, tracking, anchor) if d)


def rect(x, y, w, h):
    return f"M{x:g},{y:g}h{w:g}v{h:g}h{-w:g}z"


def grad_linear(x1, y1, x2, y2, stops):
    items = "".join(f'\n                <item android:offset="{o:g}" android:color="{c}" />' for o, c in stops)
    return (f'\n        <aapt:attr name="android:fillColor">\n            <gradient android:type="linear"'
            f' android:startX="{x1:g}" android:startY="{y1:g}" android:endX="{x2:g}" android:endY="{y2:g}">'
            f"{items}\n            </gradient>\n        </aapt:attr>")


def grad_radial(cx, cy, r, stops):
    items = "".join(f'\n                <item android:offset="{o:g}" android:color="{c}" />' for o, c in stops)
    return (f'\n        <aapt:attr name="android:fillColor">\n            <gradient android:type="radial"'
            f' android:centerX="{cx:g}" android:centerY="{cy:g}" android:gradientRadius="{r:g}">'
            f"{items}\n            </gradient>\n        </aapt:attr>")


def path(d, fill=None, grad=None, even_odd=False):
    fr = '\n        android:fillType="evenOdd"' if even_odd else ""
    if grad:
        return f'    <path\n        android:pathData="{d}"{fr}>{grad}\n    </path>\n'
    return f'    <path\n        android:fillColor="{fill}"{fr}\n        android:pathData="{d}" />\n'


def vector(w, h, body, vw=None, vh=None, aapt=False, ignore=None):
    ns = '\n    xmlns:aapt="http://schemas.android.com/aapt"' if aapt else ""
    if ignore:
        ns += '\n    xmlns:tools="http://schemas.android.com/tools"'
    ig = f'\n    tools:ignore="{ignore}"' if ignore else ""
    return (HEADER + f'<vector xmlns:android="http://schemas.android.com/apk/res/android"{ns}\n'
            f'    android:width="{w}dp"\n    android:height="{h}dp"{ig}\n'
            f'    android:viewportWidth="{vw or w}"\n    android:viewportHeight="{vh or h}">\n{body}</vector>\n')


def indent(s, n=4):
    return "".join(" " * n + ln + "\n" if ln.strip() else "\n" for ln in s.splitlines())


# ---- concept A geometry, affine k*(x,y)+(tx,ty) ----
def mark(k=1.0, tx=0.0, ty=0.0, fill=None):
    P = lambda x, y: (x * k + tx, y * k + ty)
    tri = R.rounded_poly([P(41, 31), P(41, 77), P(81, 54)], 4.2 * k)
    # bands = what remains between the stripes (clip region)
    x0, x1 = tx + 30 * k, tx + 92 * k
    ys = [25.0] + [v for g in R.STRIPES_A for v in g] + [83.0]
    clip = " ".join(rect(x0, ty + ys[i] * k, x1 - x0, (ys[i + 1] - ys[i]) * k) for i in range(0, len(ys), 2))
    grad = None if fill else grad_linear(0, ty + 30 * k, 0, ty + 78 * k, [
        (0, "#FFFFD24A"), (0.38, argb(R.GOLD400)), (0.62, argb(R.VERMILION500)), (1, argb(R.EMBER700))])
    return (f'    <group>\n        <clip-path android:pathData="{clip}" />\n'
            + indent(path(tri, fill=fill, grad=grad)) + "    </group>\n")


def background():
    full = rect(0, 0, 108, 108)
    return (path(full, grad=grad_radial(54, 36, 80, [(0, "#FF2A201A"), (1, argb(R.AMBER950))]))
            + path(full, grad=grad_radial(54, 80, 46, [(0, argb(R.VERMILION500, 0.34)), (1, argb(R.VERMILION500, 0))])))


RIBBON_INK = "#FF062A35"


def ribbon(label_fill=RIBBON_INK, band_fill=argb(R.CYAN)):
    lbl = glyph_paths("DEBUG", 7.6, 54, 74 + R.MANROPE.cap_height(7.6) / 2, label_fill, tracking=0.08, anchor="middle")
    return (f'    <group\n        android:pivotX="54"\n        android:pivotY="54"\n        android:rotation="-45">\n'
            + indent(path(rect(6, 68, 96, 12), fill=band_fill)) + indent(lbl)
            + "    </group>\n")


def mono_ribbon():
    """Monochrome: the mark with a gap around the band, the band with the label knocked out."""
    keep = rect(-80, -80, 268, 146.4) + " " + rect(-80, 81.6, 268, 106.4)  # rotated space minus y 66.4..81.6
    gl = glyph_list("DEBUG", 7.6, 54, 74 + R.MANROPE.cap_height(7.6) / 2, tracking=0.08, anchor="middle")
    # The band is cut into one slice per glyph (split between glyphs) so each even-odd path stays short.
    cuts = [6.0] + [(gl[i][2] + gl[i + 1][1]) / 2 for i in range(len(gl) - 1)] + [102.0]
    band = "".join(path(rect(cuts[i], 68, cuts[i + 1] - cuts[i], 12) + " " + gl[i][0], fill="#FFFFFFFF", even_odd=True)
                   for i in range(len(gl)))
    inner = ('<group\n    android:pivotX="54"\n    android:pivotY="54"\n    android:rotation="45">\n'
             + mark(fill="#FFFFFFFF") + "</group>\n")
    return (f'    <group\n        android:pivotX="54"\n        android:pivotY="54"\n        android:rotation="-45">\n'
            f'        <clip-path android:pathData="{keep}" />\n' + indent(inner, 8) + "    </group>\n"
            f'    <group\n        android:pivotX="54"\n        android:pivotY="54"\n        android:rotation="-45">\n'
            + indent(band) + "    </group>\n")


def banner(debug):
    size, mk = 66, 2.0
    tw = R.MANROPE.path("Telvy", size, 0, 0, "#000")[1]
    mark_w, gap = 52 * mk, 10
    x0 = (320 - (mark_w + gap + tw)) / 2
    cx, cy = x0 + mark_w / 2, 90
    body = (path(rect(0, 0, 320, 180), fill=argb(R.AMBER950))
            + path(rect(0, 0, 320, 180), grad=grad_radial(92, 118, 120, [
                (0, argb(R.VERMILION500, 0.38)), (1, argb(R.VERMILION500, 0))]))
            + mark(mk, cx - 54 * mk, cy - 54 * mk)
            + glyph_paths("Telvy", size, x0 + mark_w + gap, 90 + R.MANROPE.cap_height(size) / 2, argb(R.STONE50)))
    if debug:
        lbl = glyph_paths("DEBUG", 11, 50, 10 + R.MANROPE.cap_height(11) / 2, RIBBON_INK, tracking=0.08,
                          anchor="middle")
        body += ('    <group\n        android:rotation="45"\n        android:translateX="268"\n'
                 '        android:translateY="-2">\n'
                 + indent(path(rect(-10, 0, 120, 20), fill=argb(R.CYAN))) + indent(lbl)
                 + "    </group>\n")
    return vector(320, 180, body, aapt=True, ignore="VectorRaster")


ADAPTIVE = HEADER + """<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
"""


def write(rel, text):
    p = os.path.join(RES, rel)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    open(p, "w").write(text)


def android():
    write("main/res/mipmap-anydpi/ic_launcher.xml", ADAPTIVE)
    write("main/res/mipmap-anydpi/ic_launcher_round.xml", ADAPTIVE)
    write("main/res/drawable/ic_launcher_background.xml", vector(108, 108, background(), aapt=True))
    write("main/res/drawable/ic_launcher_foreground.xml", vector(108, 108, mark(), aapt=True))
    write("main/res/drawable/ic_launcher_monochrome.xml", vector(108, 108, mark(fill="#FFFFFFFF")))
    write("main/res/drawable/banner.xml", banner(False))
    write("debug/res/drawable/ic_launcher_foreground.xml", vector(108, 108, mark() + ribbon(), aapt=True))
    write("debug/res/drawable/ic_launcher_monochrome.xml", vector(108, 108, mono_ribbon()))
    write("debug/res/drawable/banner.xml", banner(True))


# ---- desktop ----
def desktop():
    c = R.CONCEPTS["A_sunset_play"]
    out = os.path.join(REPO, "app/desktop/icons")
    res = os.path.join(REPO, "app/desktop/src/main/resources/icon")
    os.makedirs(out, exist_ok=True)
    os.makedirs(res, exist_ok=True)

    def mac(fg):
        return R.mac_png(R.mac_svg(dict(c, fg=fg)))

    rel, dev = mac(c["fg"]), mac(c["fg"] + R.debug_band())
    rel.resize((512, 512), Image.LANCZOS).save(os.path.join(res, "telvy.png"))
    dev.resize((512, 512), Image.LANCZOS).save(os.path.join(res, "telvy-dev.png"))
    rel.resize((512, 512), Image.LANCZOS).save(os.path.join(out, "telvy.png"))
    rel.save(os.path.join(out, "telvy.ico"), sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
    with tempfile.TemporaryDirectory() as t:
        iconset = os.path.join(t, "telvy.iconset")
        os.makedirs(iconset)
        for base in (16, 32, 128, 256, 512):
            rel.resize((base, base), Image.LANCZOS).save(os.path.join(iconset, f"icon_{base}x{base}.png"))
            rel.resize((base * 2, base * 2), Image.LANCZOS).save(os.path.join(iconset, f"icon_{base}x{base}@2x.png"))
        subprocess.run(["iconutil", "-c", "icns", iconset, "-o", os.path.join(out, "telvy.icns")], check=True)


if __name__ == "__main__":
    android()
    desktop()
