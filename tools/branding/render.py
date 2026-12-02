"""Telvy icon concepts: SVG sources + PNG renders + contact sheets.

Run: python3 tools/branding/render.py .   (previews go to build/branding/; see README.md)
Everything is paths + linear/radial gradients + clip paths (no filters/text), so each SVG maps to an Android
VectorDrawable / Compose ImageVector. Text is converted to outlines from the bundled Manrope ExtraBold (OFL).
"""
import io
import math
import os
import sys

import cairosvg
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.ttLib import TTFont
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

REPO = sys.argv[1]
OUT = os.environ.get("TELVY_BRANDING_OUT", os.path.join(REPO, "build", "branding"))
FONT_DIR = os.path.join(REPO, "core/resources/src/commonMain/composeResources/font")

# Ember Sunset tokens (docs/specs/designsystem-v2.md §3.1)
AMBER950 = "#141210"
AMBER850 = "#1E1B18"
STONE50 = "#FAF8F5"
GOLD400 = "#FBBF24"
VERMILION500 = "#FF5722"
EMBER700 = "#D73B00"
CYAN = "#34DAFF"  # concept's unused tertiary; reserved here for "debug"


# ---------- text to outlines ----------
class Font:
    def __init__(self, path):
        self.tt = TTFont(path)
        self.gs = self.tt.getGlyphSet()
        self.cmap = self.tt.getBestCmap()
        self.upm = self.tt["head"].unitsPerEm
        self.cap = getattr(self.tt["OS/2"], "sCapHeight", 0) or 0.72 * self.upm

    def path(self, text, size, x, baseline, fill, tracking=0.0, anchor="start"):
        """Returns (svg, width) with text as outlines; tracking in em."""
        s = size / self.upm
        parts, adv = [], 0.0
        for ch in text:
            g = self.cmap[ord(ch)]
            pen = SVGPathPen(self.gs)
            self.gs[g].draw(pen)
            d = pen.getCommands()
            if d:
                parts.append(f'<path transform="translate({adv:.2f},0)" d="{d}"/>')
            adv += self.gs[g].width + tracking * self.upm
        adv -= tracking * self.upm
        width = adv * s
        if anchor == "middle":
            x -= width / 2
        svg = (f'<g fill="{fill}" transform="translate({x:.3f},{baseline:.3f}) scale({s:.5f},{-s:.5f})">'
               + "".join(parts) + "</g>")
        return svg, width

    def cap_height(self, size):
        return self.cap * size / self.upm


MANROPE = Font(os.path.join(FONT_DIR, "manrope_extrabold.ttf"))


# ---------- geometry helpers ----------
def rounded_poly(pts, r):
    """Polygon with rounded corners (quadratic through each vertex)."""
    n = len(pts)
    d = []
    for i in range(n):
        p0, p1, p2 = pts[i - 1], pts[i], pts[(i + 1) % n]

        def toward(a, b, dist):
            dx, dy = b[0] - a[0], b[1] - a[1]
            ln = math.hypot(dx, dy)
            return (a[0] + dx / ln * dist, a[1] + dy / ln * dist)

        a = toward(p1, p0, r)
        b = toward(p1, p2, r)
        d.append(f"{'M' if i == 0 else 'L'}{a[0]:.2f},{a[1]:.2f} Q{p1[0]:.2f},{p1[1]:.2f} {b[0]:.2f},{b[1]:.2f}")
    return " ".join(d) + " Z"


def rrect(x, y, w, h, r):
    return (f"M{x + r},{y} H{x + w - r} Q{x + w},{y} {x + w},{y + r} V{y + h - r} Q{x + w},{y + h} {x + w - r},{y + h}"
            f" H{x + r} Q{x},{y + h} {x},{y + h - r} V{y + r} Q{x},{y} {x + r},{y} Z")


def superellipse(cx, cy, half, n=5.0, steps=256):
    pts = []
    for i in range(steps):
        t = 2 * math.pi * i / steps
        c, s = math.cos(t), math.sin(t)
        x = cx + half * math.copysign(abs(c) ** (2 / n), c)
        y = cy + half * math.copysign(abs(s) ** (2 / n), s)
        pts.append(f"{x:.2f},{y:.2f}")
    return "M" + " L".join(pts) + " Z"


def svg_doc(w, h, body, vb=None):
    vb = vb or f"0 0 {w} {h}"
    return (f'<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" '
            f'width="{w}" height="{h}" viewBox="{vb}">{body}</svg>')


def render(svg, w, h):
    png = cairosvg.svg2png(bytestring=svg.encode(), output_width=w, output_height=h)
    return Image.open(io.BytesIO(png)).convert("RGBA")


def save(name, svg, w, h):
    path = os.path.join(OUT, name)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    if name.endswith(".svg"):
        open(path, "w").write(svg)
        return None
    img = render(svg, w, h)
    img.save(path)
    return img


# ---------- concepts (108x108 adaptive-icon space, safe zone r=33 around 54,54) ----------
DARK_BG = f"""
<defs>
  <radialGradient id="bgA" cx="54" cy="36" r="80" gradientUnits="userSpaceOnUse">
    <stop offset="0" stop-color="#2A201A"/><stop offset="1" stop-color="{AMBER950}"/>
  </radialGradient>
  <radialGradient id="bgGlow" cx="54" cy="80" r="46" gradientUnits="userSpaceOnUse">
    <stop offset="0" stop-color="{VERMILION500}" stop-opacity="0.34"/>
    <stop offset="1" stop-color="{VERMILION500}" stop-opacity="0"/>
  </radialGradient>
</defs>
<rect width="108" height="108" fill="url(#bgA)"/>
<rect width="108" height="108" fill="url(#bgGlow)"/>
"""

SUNSET_GRAD = f"""
<linearGradient id="sun" x1="0" y1="30" x2="0" y2="78" gradientUnits="userSpaceOnUse">
  <stop offset="0" stop-color="#FFD24A"/><stop offset="0.38" stop-color="{GOLD400}"/>
  <stop offset="0.62" stop-color="{VERMILION500}"/><stop offset="1" stop-color="{EMBER700}"/>
</linearGradient>"""

# A: Sunset Play — play triangle cut by retro sunset stripes
TRI_A = rounded_poly([(41, 31), (41, 77), (81, 54)], 4.2)
STRIPES_A = [(57.0, 59.0), (63.0, 65.6), (69.2, 72.6)]


def bands_clip(gaps, top=0, bottom=108):
    d, y = [], top
    for g0, g1 in gaps:
        d.append(f"M0,{y} H108 V{g0} H0 Z")
        y = g1
    d.append(f"M0,{y} H108 V{bottom} H0 Z")
    return " ".join(d)


def concept_a_fg(fill="url(#sun)", defs=True):
    return (f"<defs>{SUNSET_GRAD if defs else ''}<clipPath id='bandsA'><path d='{bands_clip(STRIPES_A)}'/></clipPath></defs>"
            f"<g clip-path='url(#bandsA)'><path d='{TRI_A}' fill='{fill}'/></g>")


# B: Ember T — dark T monogram + gold play on an ember tile
T_BAR_B = rrect(31, 32, 46, 11.5, 3.2)
T_STEM_B = rrect(39.5, 32, 11.5, 45, 3.2)
TRI_B = rounded_poly([(56.5, 50), (56.5, 74), (77, 62)], 3.2)
EMBER_BG = f"""
<defs>
  <linearGradient id="emb" x1="18" y1="18" x2="90" y2="90" gradientUnits="userSpaceOnUse">
    <stop offset="0" stop-color="#FF7A3D"/><stop offset="0.45" stop-color="{VERMILION500}"/>
    <stop offset="1" stop-color="#B83200"/>
  </linearGradient>
  <radialGradient id="embHi" cx="34" cy="26" r="46" gradientUnits="userSpaceOnUse">
    <stop offset="0" stop-color="{GOLD400}" stop-opacity="0.45"/><stop offset="1" stop-color="{GOLD400}" stop-opacity="0"/>
  </radialGradient>
</defs>
<rect width="108" height="108" fill="url(#emb)"/><rect width="108" height="108" fill="url(#embHi)"/>
"""


def concept_b_fg(t=AMBER950, tri=GOLD400):
    return f"<path d='{T_BAR_B} {T_STEM_B}' fill='{t}'/><path d='{TRI_B}' fill='{tri}'/>"


# C: Ember Flame — flame with a play-shaped hollow
FLAME_C = ("M54,80.5 C40.5,80.5 31.5,71 31.5,59.5 C31.5,49 38,42.5 43.5,34.5 C45,40.5 48,44 52,45.5 "
           "C50.5,37 55,30 62.5,25.5 C61.5,33.5 66,40 71,46.5 C75,51.5 77.5,55.5 77.5,61 C77.5,72 68,80.5 54,80.5 Z")
HOLE_C = rounded_poly([(47.5, 53.5), (47.5, 72.5), (64, 63)], 2.4)
FLAME_GRAD = f"""
<radialGradient id="flame" cx="54" cy="70" r="40" gradientUnits="userSpaceOnUse">
  <stop offset="0" stop-color="#FFD24A"/><stop offset="0.35" stop-color="{GOLD400}"/>
  <stop offset="0.65" stop-color="{VERMILION500}"/><stop offset="1" stop-color="{EMBER700}"/>
</radialGradient>"""


def concept_c_fg(fill="url(#flame)", defs=True):
    return f"<defs>{FLAME_GRAD if defs else ''}</defs><path fill-rule='evenodd' d='{FLAME_C} {HOLE_C}' fill='{fill}'/>"


# D: Focus Frame — the TV focus ring (vermilion) around a gold T, with glow
FRAME_OUT_D = rrect(28, 33, 52, 40, 9)
FRAME_IN_D = rrect(32.5, 37.5, 43, 31, 5.5)
T_D = rrect(42, 44, 24, 6.5, 2) + " " + rrect(50.75, 44, 6.5, 19, 2)
STAND_D = rrect(44, 76.5, 20, 3.2, 1.6)
GLOW_D = f"""
<radialGradient id="ringGlow" cx="54" cy="53" r="38" gradientUnits="userSpaceOnUse">
  <stop offset="0.45" stop-color="{VERMILION500}" stop-opacity="0.40"/>
  <stop offset="1" stop-color="{VERMILION500}" stop-opacity="0"/>
</radialGradient>"""


def concept_d_fg(ring=VERMILION500, t=GOLD400, glow=True):
    g = f"<defs>{GLOW_D}</defs><rect width='108' height='108' fill='url(#ringGlow)'/>" if glow else ""
    return (g + f"<path fill-rule='evenodd' d='{FRAME_OUT_D} {FRAME_IN_D}' fill='{ring}'/>"
            f"<path d='{T_D}' fill='{t}'/><path d='{STAND_D}' fill='{ring}'/>")


PLAIN_DARK_BG = f"<rect width='108' height='108' fill='{AMBER950}'/>"

CONCEPTS = {
    "A_sunset_play": dict(
        title="A · Sunset Play", bg=DARK_BG, fg=concept_a_fg(),
        mono=concept_a_fg(fill="#FFFFFF", defs=False), word=STONE50, banner_bg="dark",
        note="Play triangle cut by retro sunset stripes; gold→vermilion→ember gradient on warm black."),
    "B_ember_t": dict(
        title="B · Ember T", bg=EMBER_BG, fg=concept_b_fg(),
        mono=concept_b_fg("#FFFFFF", "#FFFFFF"), word=AMBER950, banner_bg="ember",
        note="T monogram + gold play on a bright ember tile; strongest shelf presence."),
    "C_ember_flame": dict(
        title="C · Ember Flame", bg=DARK_BG, fg=concept_c_fg(),
        mono=concept_c_fg(fill="#FFFFFF", defs=False), word=STONE50, banner_bg="dark",
        note="An ember/flame whose hollow is a play button; most literal 'Ember'."),
    "D_focus_frame": dict(
        title="D · Focus Frame", bg=PLAIN_DARK_BG, fg=concept_d_fg(),
        mono=concept_d_fg("#FFFFFF", "#FFFFFF", glow=False), word=STONE50, banner_bg="dark",
        note="The TV focus ring (vermilion) as a screen around a gold T; references the 10-foot UI."),
}

# ---------- debug overlays (108 space) ----------
def debug_band(text="DEBUG", label_fill="#062A35"):
    label, _ = MANROPE.path(text, 7.6, 54, 74 + MANROPE.cap_height(7.6) / 2, label_fill, tracking=0.08, anchor="middle")
    return (f"<g transform='rotate(-45 54 54)'><rect x='6' y='68' width='96' height='12' fill='{CYAN}'/>"
            f"{label}</g>")


def debug_badge(bg_ring=AMBER950, letter_fill="#062A35"):
    letter, _ = MANROPE.path("D", 9.5, 74, 34 + MANROPE.cap_height(9.5) / 2, letter_fill, anchor="middle")
    return f"<circle cx='74' cy='34' r='9.4' fill='{bg_ring}'/><circle cx='74' cy='34' r='7.6' fill='{CYAN}'/>{letter}"


_mask_id = [0]


def knocked(body, black):
    """`body` with `black` shapes cut out (SVG mask; Phase 2 bakes this into plain paths for VectorDrawable)."""
    _mask_id[0] += 1
    m = f"k{_mask_id[0]}"
    return (f"<defs><mask id='{m}' maskUnits='userSpaceOnUse' x='0' y='0' width='108' height='108'>"
            f"<rect width='108' height='108' fill='#fff'/>{black}</mask></defs><g mask='url(#{m})'>{body}</g>")


def mono_band(mono):
    gap = "<g transform='rotate(-45 54 54)'><rect x='0' y='66.4' width='108' height='15.2' fill='#000'/></g>"
    band = "<g transform='rotate(-45 54 54)'><rect x='6' y='68' width='96' height='12' fill='#fff'/></g>"
    label = MANROPE.path("DEBUG", 7.6, 54, 74 + MANROPE.cap_height(7.6) / 2, "#000", tracking=0.08, anchor="middle")[0]
    return [("add", mono), ("cut", gap), ("add", band), ("cut", f"<g transform='rotate(-45 54 54)'>{label}</g>")]


def mono_badge(mono):
    letter = MANROPE.path("D", 9.5, 74, 34 + MANROPE.cap_height(9.5) / 2, "#000", anchor="middle")[0]
    return [("add", mono), ("cut", "<circle cx='74' cy='34' r='9.4' fill='#000'/>"),
            ("add", "<circle cx='74' cy='34' r='7.6' fill='#fff'/>"), ("cut", letter)]


def mono_svg(mono):
    """Monochrome layer SVG; op lists become nested SVG masks (Phase 2 bakes them into plain paths)."""
    if isinstance(mono, str):
        return mono
    body = ""
    for op, svg in mono:
        body = body + svg if op == "add" else knocked(body, svg)
    return body


def mono_alpha(mono):
    ops = [("add", mono)] if isinstance(mono, str) else mono
    alpha = Image.new("L", (108 * S, 108 * S), 0)
    for op, svg in ops:
        a = render(layer_svg(svg), 108 * S, 108 * S).split()[3]
        alpha = ImageChops.lighter(alpha, a) if op == "add" else ImageChops.subtract(alpha, a)
    return alpha


SLATE_BG = f"""
<defs>
  <radialGradient id="slate" cx="54" cy="36" r="80" gradientUnits="userSpaceOnUse">
    <stop offset="0" stop-color="#2E3C4B"/><stop offset="1" stop-color="#10161D"/>
  </radialGradient>
  <radialGradient id="slateGlow" cx="54" cy="80" r="46" gradientUnits="userSpaceOnUse">
    <stop offset="0" stop-color="{CYAN}" stop-opacity="0.22"/><stop offset="1" stop-color="{CYAN}" stop-opacity="0"/>
  </radialGradient>
</defs>
<rect width="108" height="108" fill="url(#slate)"/><rect width="108" height="108" fill="url(#slateGlow)"/>
"""

# ---------- renderers ----------
S = 6  # 108dp layer rendered at 648 px, so the 72dp visible area is 432 px


def layer_svg(body):
    return svg_doc(108, 108, body)


def adaptive(bg, fg):
    full = render(layer_svg(bg), 108 * S, 108 * S)
    full.alpha_composite(render(layer_svg(fg), 108 * S, 108 * S))
    return full


def mask(kind, size):
    m = Image.new("L", (size * 4, size * 4), 0)
    d = ImageDraw.Draw(m)
    z = size * 4
    if kind == "circle":
        d.ellipse([0, 0, z - 1, z - 1], fill=255)
    elif kind == "rounded":
        d.rounded_rectangle([0, 0, z - 1, z - 1], radius=int(z * 0.18), fill=255)
    elif kind == "squircle":
        n, pts = 4.2, []
        for i in range(720):
            t = 2 * math.pi * i / 720
            c, s = math.cos(t), math.sin(t)
            pts.append((z / 2 + z / 2 * math.copysign(abs(c) ** (2 / n), c),
                        z / 2 + z / 2 * math.copysign(abs(s) ** (2 / n), s)))
        d.polygon(pts, fill=255)
    return m.resize((size, size), Image.LANCZOS)


def masked(full, kind, size=432):
    o = (108 * S - 72 * S) // 2
    vis = full.crop((o, o, o + 72 * S, o + 72 * S)).resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(vis, (0, 0), mask(kind, size))
    return out


def safe_zone_guide(full):
    img = full.resize((432, 432), Image.LANCZOS)
    d = ImageDraw.Draw(img)
    k = 4  # px per dp
    o = 18 * k
    d.rectangle([o, o, 432 - o, 432 - o], outline=(255, 255, 255, 150), width=2)  # 72dp visible area
    r = 33 * k
    d.ellipse([216 - r, 216 - r, 216 + r, 216 + r], outline=(52, 218, 255, 230), width=2)  # 66dp safe zone
    return img


def themed(mono_svg, size=432, dark=True):
    alpha = mono_alpha(mono_svg)
    bgc, fgc = ((0x3B, 0x30, 0x27), (0xFF, 0xDC, 0xBE)) if dark else ((0xFF, 0xDC, 0xBE), (0x4A, 0x2C, 0x12))
    full = Image.new("RGBA", alpha.size, bgc + (255,))
    full.paste(Image.new("RGBA", alpha.size, fgc + (255,)), (0, 0), alpha)
    return masked(full, "circle", size)


def mark_group(fg, cx, cy, scale):
    return f"<g transform='translate({cx},{cy}) scale({scale}) translate(-54,-54)'>{fg}</g>"


def banner_svg(c, extra=""):
    if c["banner_bg"] == "ember":
        bg = f"""<defs><linearGradient id="bEmb" x1="0" y1="0" x2="320" y2="180" gradientUnits="userSpaceOnUse">
          <stop offset="0" stop-color="#FF7A3D"/><stop offset="0.5" stop-color="{VERMILION500}"/>
          <stop offset="1" stop-color="#B83200"/></linearGradient>
          <radialGradient id="bHi" cx="70" cy="40" r="170" gradientUnits="userSpaceOnUse">
          <stop offset="0" stop-color="{GOLD400}" stop-opacity="0.4"/><stop offset="1" stop-color="{GOLD400}" stop-opacity="0"/>
          </radialGradient></defs>
          <rect width="320" height="180" fill="url(#bEmb)"/><rect width="320" height="180" fill="url(#bHi)"/>"""
    else:
        bg = f"""<defs><radialGradient id="bGlow" cx="92" cy="118" r="120" gradientUnits="userSpaceOnUse">
          <stop offset="0" stop-color="{VERMILION500}" stop-opacity="0.38"/>
          <stop offset="1" stop-color="{VERMILION500}" stop-opacity="0"/></radialGradient></defs>
          <rect width="320" height="180" fill="{AMBER950}"/><rect width="320" height="180" fill="url(#bGlow)"/>"""
    size = 66
    _, tw = MANROPE.path("Telvy", size, 0, 0, "#000")
    mark_w, gap = 52 * 2.0, 10
    x0 = (320 - (mark_w + gap + tw)) / 2
    word, _ = MANROPE.path("Telvy", size, x0 + mark_w + gap, 90 + MANROPE.cap_height(size) / 2, c["word"])
    return svg_doc(320, 180, bg + mark_group(c["fg"], x0 + mark_w / 2, 90, 2.0) + word + extra)


def mac_svg(c):
    tile = superellipse(512, 512, 412, n=5.0)
    s = 824 / 78
    return svg_doc(1024, 1024, f"""
      <defs><clipPath id="tile"><path d="{tile}"/></clipPath>
        <linearGradient id="gloss" x1="0" y1="100" x2="0" y2="560" gradientUnits="userSpaceOnUse">
          <stop offset="0" stop-color="#FFFFFF" stop-opacity="0.20"/><stop offset="1" stop-color="#FFFFFF" stop-opacity="0"/>
        </linearGradient></defs>
      <g clip-path="url(#tile)">
        {mark_group(c['bg'], 512, 512, s)}
        {mark_group(c['fg'], 512, 512, s)}
        <rect width="1024" height="1024" fill="url(#gloss)"/>
      </g>
      <path d="{tile}" fill="none" stroke="#FFFFFF" stroke-opacity="0.22" stroke-width="3"/>""")


def mac_png(svg):
    img = render(svg, 1024, 1024)
    shadow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    a = img.split()[3].point(lambda v: int(v * 0.45))
    sh = Image.new("RGBA", img.size, (0, 0, 0, 255))
    sh.putalpha(a)
    shadow.paste(sh, (0, 14), sh)
    shadow = shadow.filter(ImageFilter.GaussianBlur(18))
    shadow.alpha_composite(img)
    return shadow


def small_strip(icon432):
    """48dp at 1x (48px) and 2x (96px) on a dark and a light launcher."""
    w, h = 300, 260
    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    for row, bgc in enumerate([(18, 18, 20), (242, 239, 234)]):
        panel = Image.new("RGBA", (w, h // 2), bgc + (255,))
        i96 = icon432.resize((96, 96), Image.LANCZOS)
        i48 = icon432.resize((48, 48), Image.LANCZOS)
        panel.alpha_composite(i96, (30, 17))
        panel.alpha_composite(i48, (160, 41))
        panel.alpha_composite(icon432.resize((32, 32), Image.LANCZOS), (240, 49))
        img.paste(panel, (0, row * h // 2))
    return img


def write_concept(key, c):
    d = os.path.join(OUT, key)
    os.makedirs(d, exist_ok=True)
    srcs = {"background.svg": c["bg"], "foreground.svg": c["fg"], "monochrome.svg": c["mono"]}
    for n, body in srcs.items():
        open(os.path.join(d, n), "w").write(layer_svg(body))
    full = adaptive(c["bg"], c["fg"])
    full.resize((432, 432), Image.LANCZOS).save(os.path.join(d, "adaptive_full_108dp.png"))
    guide = safe_zone_guide(full)
    guide.save(os.path.join(d, "safe_zone_guide.png"))
    shapes = {k: masked(full, k) for k in ("circle", "squircle", "rounded")}
    for k, im in shapes.items():
        im.save(os.path.join(d, f"adaptive_{k}_432.png"))
    th_dark, th_light = themed(c["mono"]), themed(c["mono"], dark=False)
    th_dark.save(os.path.join(d, "themed_monochrome_dark.png"))
    th_light.save(os.path.join(d, "themed_monochrome_light.png"))
    bsvg = banner_svg(c)
    open(os.path.join(d, "tv_banner.svg"), "w").write(bsvg)
    banner = render(bsvg, 640, 360)
    render(bsvg, 320, 180).save(os.path.join(d, "tv_banner_320x180.png"))
    banner.save(os.path.join(d, "tv_banner_640x360.png"))
    msvg = mac_svg(c)
    open(os.path.join(d, "macos_1024.svg"), "w").write(msvg)
    mac = mac_png(msvg)
    mac.save(os.path.join(d, "macos_1024.png"))
    small = small_strip(shapes["circle"])
    small.save(os.path.join(d, "small_48dp_dark_light.png"))
    return dict(guide=guide, banner=banner, mac=mac, small=small, themed=th_dark, **shapes)


# ---------- contact sheet ----------
INTER = os.path.join(FONT_DIR, "inter_semibold.ttf")
MANROPE_TTF = os.path.join(FONT_DIR, "manrope_extrabold.ttf")


def sheet(rows, cols, title, path, row_notes=None):
    cell = 216
    widths = [w for _, w in cols]
    pad, label_h, head_h, row_label_w = 24, 34, 112, 220
    W = row_label_w + sum(widths) + pad * (len(cols) + 1)
    rh = max(cell, 216) + label_h + pad
    H = head_h + rh * len(rows) + pad
    img = Image.new("RGBA", (W, H), (20, 18, 16, 255))
    d = ImageDraw.Draw(img)
    f_title, f_lbl, f_row = ImageFont.truetype(MANROPE_TTF, 34), ImageFont.truetype(INTER, 15), ImageFont.truetype(MANROPE_TTF, 22)
    f_note = ImageFont.truetype(os.path.join(FONT_DIR, "inter_regular.ttf"), 13)
    d.text((pad, 24), title, font=f_title, fill=(250, 248, 245))
    x = row_label_w + pad
    for (name, w) in cols:
        d.text((x, head_h - 26), name, font=f_lbl, fill=(214, 207, 199))
        x += w + pad
    for r, (rname, ims) in enumerate(rows):
        y = head_h + r * rh
        d.text((pad, y + 10), rname, font=f_row, fill=(250, 248, 245))
        if row_notes:
            words, line, ly = row_notes[r].split(), "", y + 46
            for wd in words:
                if d.textlength(line + " " + wd, font=f_note) > row_label_w - pad - 8:
                    d.text((pad, ly), line.strip(), font=f_note, fill=(148, 139, 130))
                    line, ly = wd, ly + 18
                else:
                    line += " " + wd
            d.text((pad, ly), line.strip(), font=f_note, fill=(148, 139, 130))
        x = row_label_w + pad
        for (name, w), im in zip(cols, ims):
            if im is not None:
                im = im.copy()
                im.thumbnail((w, cell), Image.LANCZOS)
                img.alpha_composite(im, (x, y + (cell - im.height) // 2))
            x += w + pad
    img.convert("RGB").save(path)


def main():
    results = {k: write_concept(k, c) for k, c in CONCEPTS.items()}
    cols = [("Safe zone 66dp / 72dp", 216), ("Circle", 216), ("Squircle", 216), ("Rounded square", 216),
            ("Themed (monochrome)", 216), ("Android TV banner 320×180", 384), ("macOS 1024", 216),
            ("48dp: 2x · 1x · 32px", 300)]
    rows = [(c["title"], [results[k][n] for n in ("guide", "circle", "squircle", "rounded", "themed", "banner", "mac", "small")])
            for k, c in CONCEPTS.items()]
    sheet(rows, cols, "Telvy icon concepts — Ember Sunset", os.path.join(OUT, "contact_sheet.png"),
          [c["note"] for c in CONCEPTS.values()])

    # Current icon for reference
    cur = svg_doc(108, 108, "<rect width='108' height='108' fill='#1E88E5'/><path d='M40,30 L80,54 L40,78 Z' fill='#fff'/>")
    render(cur, 432, 432).save(os.path.join(OUT, "current_icon.png"))

    debug_variants(DEBUG_CONCEPT)


DEBUG_CONCEPT = os.environ.get("DEBUG_CONCEPT", "A_sunset_play")


def debug_variants(key):
    c = CONCEPTS[key]
    d = os.path.join(OUT, "debug", key)
    os.makedirs(d, exist_ok=True)
    variants = {
        "release": dict(bg=c["bg"], fg=c["fg"], mono=c["mono"], banner=""),
        "D1_ribbon": dict(bg=c["bg"], fg=c["fg"] + debug_band(), mono=mono_band(c["mono"]),
                          banner=f"<g transform='translate(268,-2)'><g transform='rotate(45)'>"
                                 f"<rect x='-10' y='0' width='120' height='20' fill='{CYAN}'/>"
                                 + MANROPE.path("DEBUG", 11, 50, 10 + MANROPE.cap_height(11) / 2, "#062A35",
                                                tracking=0.08, anchor="middle")[0] + "</g></g>"),
        "D2_slate_bg": dict(bg=SLATE_BG, fg=c["fg"], mono=mono_badge(c["mono"]),
                            banner="SLATE"),
        "D3_corner_badge": dict(bg=c["bg"], fg=c["fg"] + debug_badge(), mono=mono_badge(c["mono"]),
                                banner=f"<circle cx='296' cy='24' r='14' fill='{CYAN}'/>"
                                       + MANROPE.path("D", 16, 296, 24 + MANROPE.cap_height(16) / 2, "#062A35",
                                                      anchor="middle")[0]),
    }
    rows = []
    for name, v in variants.items():
        vd = os.path.join(d, name)
        os.makedirs(vd, exist_ok=True)
        for n, body in (("background.svg", v["bg"]), ("foreground.svg", v["fg"]), ("monochrome.svg", mono_svg(v["mono"]))):
            open(os.path.join(vd, n), "w").write(layer_svg(body))
        full = adaptive(v["bg"], v["fg"])
        circle, rounded = masked(full, "circle"), masked(full, "rounded")
        th = themed(v["mono"])
        cb = dict(c)
        extra = v["banner"]
        if extra == "SLATE":
            extra = ""
            cb["banner_bg"] = "slate"
        bsvg = banner_svg(cb, extra)
        if cb["banner_bg"] == "slate":
            bsvg = bsvg.replace(f'fill="{AMBER950}"', 'fill="#121920"').replace(
                f'stop-color="{VERMILION500}" stop-opacity="0.38"', f'stop-color="{CYAN}" stop-opacity="0.26"').replace(
                f'stop-color="{VERMILION500}" stop-opacity="0"', f'stop-color="{CYAN}" stop-opacity="0"')
        open(os.path.join(vd, "tv_banner.svg"), "w").write(bsvg)
        banner = render(bsvg, 640, 360)
        banner.save(os.path.join(vd, "tv_banner_640x360.png"))
        circle.save(os.path.join(vd, "adaptive_circle_432.png"))
        rounded.save(os.path.join(vd, "adaptive_rounded_432.png"))
        th.save(os.path.join(vd, "themed_monochrome_dark.png"))
        small = small_strip(circle)
        rows.append((name.replace("_", " "), [circle, rounded, th, banner, small]))
    sheet(rows, [("Circle", 216), ("Rounded square", 216), ("Themed (monochrome)", 216),
                 ("Android TV banner", 384), ("48dp: 2x · 1x · 32px", 300)],
          f"Debug vs release — {c['title']}", os.path.join(OUT, f"debug_sheet_{key}.png"),
          ["Release build: unchanged brand icon.",
           "Cyan 'DEBUG' diagonal ribbon on the foreground + monochrome layers.",
           "Cool slate background layer only (brand mark unchanged) + badge on the themed icon.",
           "Small cyan 'D' badge, top-right inside the safe zone."])


if __name__ == "__main__":
    main()
