#!/usr/bin/env python3
"""
Bloodlan v0.5.0 Launch Film ("One Room, One Take")
1920x1080 @ 60fps, 24.0s (1440 frames)

Uses 100% REAL captured bloodlan-gui v0.5.0 pixels, exact sampled palette
(#111013 canvas, #BF2940 radar ring, #19171C chrome), real Scott Buckley
"Resonance" (CC BY 4.0) locked to its measured 10.90s drop (0.82 + n * 0.90s),
Kenney Interface Sounds (CC0), and Joseph Sardin short air pass (CC0).
Two-pass FFmpeg loudnorm (-14.5 LUFS, -1.2 dBTP).

Modes:
  python3 render_promo.py --proofs   # Fast local keyframes + 360px mobile sheet
  python3 render_promo.py            # Full 1080p60 render (run on GitHub Actions)
"""
import math
import os
import re
import subprocess
import sys
import wave
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

W, H = 1920, 1080
FPS = 60
DUR = 24.0
N_FRAMES = int(FPS * DUR)
ROOT = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(ROOT, "assets")
OUT_DIR = os.environ.get("OUT_DIR", os.path.join(ROOT, "out"))
os.makedirs(OUT_DIR, exist_ok=True)

# Exact eyedropper palette from real captures
BG = (17, 16, 19)            # #111013 chat pane
SIDEBAR = (25, 23, 28)       # #19171C header/sidebar
RING_RED = (191, 41, 64)     # #BF2940 exact icon drop mid-tone
DROP_HI = (207, 48, 71)      # #CF3047 icon top
DROP_LO = (161, 30, 52)      # #A11E34 icon bottom
DROP_TRACE = (138, 30, 48)   # #8A1E30 dimmed glass-trace arc
ONLINE = (56, 201, 118)      # #38C976
LAVENDER = (191, 166, 242)   # #BFA6F2
TEXT_HI = (242, 239, 245)    # #F2EFF5 crisp keynote white
TEXT_MID = (176, 170, 188)   # #B0AABC readable on #111013 at 360px
CREDIT_COL = (156, 144, 154) # #9C909A
WHITE = (255, 255, 255)
HAIRLINE = (255, 255, 255, 24)

def pick_font(cands, size, fc_query=None):
    for p in cands:
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    if fc_query:
        try:
            out = subprocess.check_output(["fc-match", "-f", "%{file}", fc_query], text=True).strip()
            if out and os.path.exists(out):
                return ImageFont.truetype(out, size)
        except Exception:
            pass
    return ImageFont.load_default()

BOLD_CANDS = [
    "/usr/share/fonts/truetype/inter/Inter-Bold.ttf",
    "/usr/share/fonts/opentype/inter/Inter-Bold.otf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
]
MED_CANDS = [
    "/usr/share/fonts/truetype/inter/Inter-Medium.ttf",
    "/usr/share/fonts/opentype/inter/Inter-Medium.otf",
    "/usr/share/fonts/truetype/inter/Inter-Regular.ttf",
    "/usr/share/fonts/opentype/inter/Inter-Regular.otf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]

F_COPY = pick_font(MED_CANDS, 54, "Inter:style=Medium")
F_SUB = pick_font(MED_CANDS, 28, "Inter:style=Regular")
F_TAG = pick_font(MED_CANDS, 24, "Inter:style=Medium")
F_BRAND = pick_font(BOLD_CANDS, 122, "Inter:style=Bold")
F_BRAND_META = pick_font(MED_CANDS, 30, "Inter:style=Medium")
F_CREDIT = pick_font(MED_CANDS, 20, "Inter:style=Regular")
print(f"Fonts: copy={getattr(F_COPY, 'path', 'default')}, brand={getattr(F_BRAND, 'path', 'default')}")

# Easing
def clamp01(x): return 0.0 if x < 0.0 else (1.0 if x > 1.0 else x)
def lerp(a, b, t): return a + (b - a) * t
def seg(t, t0, t1): return clamp01((t - t0) / max(1e-6, t1 - t0))
def ease_out_cubic(x):
    x = clamp01(x)
    return 1.0 - (1.0 - x) ** 3
def ease_out_quint(x):
    x = clamp01(x)
    return 1.0 - (1.0 - x) ** 5
def ease_in_out(x):
    x = clamp01(x)
    return x * x * (3.0 - 2.0 * x)
def ease_out_back(x):
    x = clamp01(x)
    c1, c3 = 1.35, 2.35
    return 1.0 + c3 * (x - 1.0) ** 3 + c1 * (x - 1.0) ** 2

# Rounded crop helper (zero white corners or shadow fringe)
def rounded_mask(w, h, r):
    s = 2
    m = Image.new("L", (w * s, h * s), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, w * s - 1, h * s - 1], radius=r * s, fill=255)
    return m.resize((w, h), Image.LANCZOS)

def crop_real(im, box, scale=1.0, radius=14, sharpen=False, border=False):
    sub = im.crop(box).convert("RGBA")
    if scale != 1.0:
        nw = max(1, int(round(sub.width * scale)))
        nh = max(1, int(round(sub.height * scale)))
        sub = sub.resize((nw, nh), Image.LANCZOS)
        if sharpen:
            sub = sub.filter(ImageFilter.UnsharpMask(radius=0.8, percent=55, threshold=2))
    if radius > 0:
        sub.putalpha(rounded_mask(sub.width, sub.height, radius))
    if border:
        bd = Image.new("RGBA", sub.size, (0, 0, 0, 0))
        ImageDraw.Draw(bd).rounded_rectangle(
            [0, 0, sub.width - 1, sub.height - 1],
            radius=radius, outline=HAIRLINE, width=1
        )
        sub = Image.alpha_composite(sub, bd)
    return sub

def paste_alpha(dst, src, x, y, alpha=1.0):
    if alpha <= 0.005:
        return
    if alpha < 0.999:
        arr = np.array(src)
        arr[:, :, 3] = (arr[:, :, 3].astype(np.float32) * clamp01(alpha)).astype(np.uint8)
        src = Image.fromarray(arr, "RGBA")
    dst.alpha_composite(src, (int(round(x)), int(round(y))))

def draw_center_text(layer, text, y, font, color, alpha=1.0, dy=0.0):
    if alpha <= 0.005:
        return
    d = ImageDraw.Draw(layer)
    bb = d.textbbox((0, 0), text, font=font)
    tx = (W - (bb[2] - bb[0])) / 2.0
    col = (color[0], color[1], color[2], int(255 * clamp01(alpha)))
    d.text((tx, y + dy), text, font=font, fill=col)

def draw_round_arc(draw, cx, cy, r, a0, a1, width, color):
    draw.arc([cx - r, cy - r, cx + r, cy + r], start=a0, end=a1, fill=color, width=width)
    rmid = r - width / 2.0
    cap_r = width / 2.0
    for deg in (a0, a1):
        rad = math.radians(deg)
        px = cx + rmid * math.cos(rad)
        py = cy + rmid * math.sin(rad)
        draw.ellipse([px - cap_r, py - cap_r, px + cap_r, py + cap_r], fill=color)

def draw_radar_ring(layer, cx, cy, r, width=2, alpha=1.0, color=RING_RED):
    if alpha <= 0.005 or r < 2:
        return
    d = ImageDraw.Draw(layer)
    col = (color[0], color[1], color[2], int(255 * clamp01(alpha)))
    d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=col, width=max(1, int(round(width))))

# Build crisp icon WITH dynamic arc opacities (over exact crimson drop — ZERO black holes!)
def make_drop_with_arcs(sz, outer_a=1.0, inner_a=1.0, dot_a=1.0, drop_a=1.0, with_box=True):
    S = sz * 2
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    pad = int(S * 0.05)

    if with_box and drop_a > 0.01:
        bmask = Image.new("L", (S, S), 0)
        ImageDraw.Draw(bmask).rounded_rectangle([pad, pad, S - pad, S - pad], radius=int(S * 0.22), fill=int(255 * clamp01(drop_a)))
        yy = np.linspace(0, 1, S)[:, None]
        xx = np.linspace(0, 1, S)[None, :]
        t = np.clip((xx + yy) * 0.5, 0, 1)
        arr = np.zeros((S, S, 4), dtype=np.uint8)
        arr[:, :, 0] = (34 + (17 - 34) * t).astype(np.uint8)
        arr[:, :, 1] = (21 + (13 - 21) * t).astype(np.uint8)
        arr[:, :, 2] = (26 + (19 - 26) * t).astype(np.uint8)
        arr[:, :, 3] = 255
        img.paste(Image.fromarray(arr, "RGBA"), (0, 0), bmask)
        bd_a = int(255 * clamp01(drop_a))
        d.rounded_rectangle([pad, pad, S - pad, S - pad], radius=int(S * 0.22), outline=(76, 38, 49, bd_a), width=max(2, int(S * 0.014)))

    cx = S / 2.0
    cy = S * 0.62
    r = S * 0.235
    top_y = S * 0.175
    dist = cy - top_y
    cos_t = r / dist
    sin_t = math.sqrt(max(0.0, 1.0 - cos_t * cos_t))
    tx_l, tx_r = cx - r * sin_t, cx + r * sin_t
    ty = cy - r * cos_t

    if drop_a > 0.01:
        dmask = Image.new("L", (S, S), 0)
        dd = ImageDraw.Draw(dmask)
        dd.ellipse([cx - r, cy - r, cx + r, cy + r], fill=int(255 * clamp01(drop_a)))
        dd.polygon([(cx, top_y), (tx_l, ty), (tx_r, ty)], fill=int(255 * clamp01(drop_a)))
        yy = np.linspace(0, 1, S)[:, None]
        t = np.clip((yy * S - top_y) / max(1.0, (cy + r - top_y)), 0, 1)
        darr = np.zeros((S, S, 4), dtype=np.uint8)
        darr[:, :, 0] = np.repeat((DROP_HI[0] + (DROP_LO[0] - DROP_HI[0]) * t).astype(np.uint8), S, axis=1)
        darr[:, :, 1] = np.repeat((DROP_HI[1] + (DROP_LO[1] - DROP_HI[1]) * t).astype(np.uint8), S, axis=1)
        darr[:, :, 2] = np.repeat((DROP_HI[2] + (DROP_LO[2] - DROP_HI[2]) * t).astype(np.uint8), S, axis=1)
        darr[:, :, 3] = 255
        img.paste(Image.fromarray(darr, "RGBA"), (0, 0), dmask)

    def mix_arc(a):
        return (
            int(lerp(DROP_TRACE[0], 255, clamp01(a))),
            int(lerp(DROP_TRACE[1], 255, clamp01(a))),
            int(lerp(DROP_TRACE[2], 255, clamp01(a))),
            int(255 * (clamp01(drop_a) * 0.92 + clamp01(a) * 0.08)),
        )

    sw = max(2, int(S * 0.041))
    ac_y = S * 0.725
    # Dimmed glass-trace over crimson gradient when drop is visible
    if drop_a > 0.02 or outer_a > 0.02:
        draw_round_arc(d, cx, ac_y, S * 0.165, 222, 318, sw, mix_arc(outer_a))
    if drop_a > 0.02 or inner_a > 0.02:
        draw_round_arc(d, cx, ac_y, S * 0.105, 222, 318, sw, mix_arc(inner_a))
    dr = S * 0.030
    dot_col = (
        int(lerp(DROP_TRACE[0], 255, clamp01(dot_a))),
        int(lerp(DROP_TRACE[1], 255, clamp01(dot_a))),
        int(lerp(DROP_TRACE[2], 255, clamp01(dot_a))),
        255 if dot_a > 0.02 else int(255 * clamp01(drop_a)),
    )
    d.ellipse([cx - dr, ac_y - dr - S * 0.012, cx + dr, ac_y + dr - S * 0.012], fill=dot_col)
    return img.resize((sz, sz), Image.LANCZOS)

# Load REAL captures ONCE at module load
IM_CHAT = Image.open(os.path.join(ASSETS, "linux_chat.png")).convert("RGB")
IM_MEDIA = Image.open(os.path.join(ASSETS, "linux_media.png")).convert("RGB")
IM_CALL = Image.open(os.path.join(ASSETS, "linux_call_update.png")).convert("RGB")
IM_ICON_RAW = Image.open(os.path.join(ASSETS, "bloodlan_icon.png")).convert("RGBA")

# Pre-slice exact real UI assets (coordinates measured from grid overlays!)
# Inner window (zero outer shadow/border): (26, 23, 1080, 701) = 1054x678
FULL_WIN_130 = crop_real(IM_CHAT, (26, 23, 1080, 701), scale=1.30, radius=16, sharpen=True, border=True)

PEER_PIXEL_WAKE = crop_real(IM_CHAT, (36, 184, 256, 240), scale=1.55, radius=14, sharpen=True, border=True)
PEER_TAB_WAKE = crop_real(IM_CHAT, (36, 240, 256, 296), scale=1.55, radius=14, sharpen=True, border=True)

# Entire real purple bubble (quoted reply + URL + github.com card + ❤️ 2 / 👍 pills)
HERO_BUBBLE_BOX = (606, 152, 1070, 514)  # 464x362
HERO_BUBBLE_SCALE = 1.48
HERO_BUBBLE = crop_real(IM_CHAT, HERO_BUBBLE_BOX, scale=HERO_BUBBLE_SCALE, radius=18, sharpen=True, border=False)
# Exact measured concentric red ring center inside linux_chat.png: (837.75, 334.75)
HERO_DROP_REL_X = (837.75 - HERO_BUBBLE_BOX[0]) * HERO_BUBBLE_SCALE
HERO_DROP_REL_Y = (334.75 - HERO_BUBBLE_BOX[1]) * HERO_BUBBLE_SCALE

# 4 intact transfer cards @ 1.22x native scale (~480px total stack height)
S_TR = 1.22
CARD_APK = crop_real(IM_CHAT, (326, 518, 594, 616), scale=S_TR, radius=16, sharpen=True, border=True)
CARD_PDF = crop_real(IM_MEDIA, (776, 344, 1070, 426), scale=S_TR, radius=16, sharpen=True, border=True)
CARD_ZIP = crop_real(IM_MEDIA, (326, 430, 598, 530), scale=S_TR, radius=16, sharpen=True, border=True)
CARD_VOICE = crop_real(IM_MEDIA, (834, 536, 1070, 618), scale=S_TR, radius=16, sharpen=True, border=True)

# Clean real sidebar avatars with spotless circular mask (no clipped green wedge!)
def make_clean_avatar(im, x0, y0, x1, y1, scale=1.18):
    sub = im.crop((x0, y0, x1, y1)).convert("RGBA")
    arr = np.array(sub)
    # Paint over only the corner green dot pixels + its 1px border inside bottom-right quadrant
    h, w = arr.shape[:2]
    yy, xx = np.mgrid[0:h, 0:w]
    in_corner = (xx >= w - 12) & (yy >= h - 12)
    not_purple = ~((arr[:, :, 0] > 55) & (arr[:, :, 0] < 80) & (arr[:, :, 2] > 98))
    arr[in_corner & not_purple, :3] = (67, 43, 115)  # exact sidebar avatar purple #432B73
    sub = Image.fromarray(arr, "RGBA")
    nw, nh = int(round(w * scale)), int(round(h * scale))
    sub = sub.resize((nw, nh), Image.LANCZOS).filter(ImageFilter.UnsharpMask(radius=0.6, percent=45, threshold=2))
    # Anti-aliased true circle mask slightly inset (zero dark border or green wedge)
    s = 4
    m = Image.new("L", (nw * s, nh * s), 0)
    pad = int(1.5 * s)
    ImageDraw.Draw(m).ellipse([pad, pad, nw * s - 1 - pad, nh * s - 1 - pad], fill=255)
    sub.putalpha(m.resize((nw, nh), Image.LANCZOS))
    return sub

AVATAR_P = make_clean_avatar(IM_CHAT, 45, 191, 83, 229, scale=1.22)
AVATAR_L = make_clean_avatar(IM_CHAT, 45, 248, 83, 286, scale=1.22)

# Live call composite (assembled strictly from real linux_call_update.png pixels; v0.6.0 GONE, void collapsed!)
CALL_BANNER = crop_real(IM_CALL, (280, 134, 1078, 190), scale=1.42, radius=14, sharpen=True, border=False)
CALL_M1 = crop_real(IM_CALL, (296, 434, 578, 524), scale=1.34, radius=14, sharpen=True, border=False)
CALL_M2 = crop_real(IM_CALL, (864, 526, 1070, 624), scale=1.34, radius=14, sharpen=True, border=False)

def build_call_card():
    cw = CALL_BANNER.width + 36
    ch = CALL_BANNER.height + max(CALL_M1.height, CALL_M2.height) + 128
    card = Image.new("RGBA", (cw, ch), (25, 23, 28, 255))
    card.alpha_composite(CALL_BANNER, (18, 18))
    my = 18 + CALL_BANNER.height + 24
    card.alpha_composite(CALL_M1, (26, my))
    card.alpha_composite(CALL_M2, (cw - CALL_M2.width - 26, my + 78))
    card.putalpha(rounded_mask(cw, ch, 22))
    bd = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    ImageDraw.Draw(bd).rounded_rectangle([0, 0, cw - 1, ch - 1], radius=22, outline=HAIRLINE, width=1)
    return Image.alpha_composite(card, bd)

CALL_CARD = build_call_card()
ICON_LOCKUP = IM_ICON_RAW.resize((176, 176), Image.LANCZOS)

# Precompute subtle soft edge vignette with +/-0.9 LSB triangular dithering (kills 8-bit dark oval banding!)
def make_bg():
    rng = np.random.default_rng(42)
    yy = np.linspace(-1, 1, H)[:, None]
    xx = np.linspace(-1, 1, W)[None, :]
    d = np.clip(xx * xx * 0.55 + yy * yy * 0.75, 0, 1)
    r = BG[0] + (10 - BG[0]) * d * 0.5
    g = BG[1] + (9 - BG[1]) * d * 0.5
    b = BG[2] + (12 - BG[2]) * d * 0.5
    rgb = np.stack([r, g, b], axis=-1).astype(np.float32)
    rgb += rng.triangular(-0.9, 0.0, 0.9, size=rgb.shape).astype(np.float32)
    return Image.fromarray(np.clip(np.round(rgb), 0, 255).astype(np.uint8), "RGB")

BG_IMG = make_bg()

def draw_edge_dot(layer, x, y, avatar=None, label=None, alpha=1.0, active=0.0):
    if alpha <= 0.01:
        return
    d = ImageDraw.Draw(layer)
    if avatar is not None:
        paste_alpha(layer, avatar, x - avatar.width / 2, y - avatar.height / 2, alpha * (0.55 + 0.45 * active))
    else:
        r = 10
        col = (
            int(lerp(LAVENDER[0], 255, active)),
            int(lerp(LAVENDER[1], 255, active)),
            int(lerp(LAVENDER[2], 255, active)),
            int(255 * clamp01(alpha * (0.65 + 0.35 * active))),
        )
        d.ellipse([x - r, y - r, x + r, y + r], fill=col)
    if label:
        bb = d.textbbox((0, 0), label, font=F_TAG)
        lx = x - (bb[2] - bb[0]) / 2 if avatar is not None else x - (bb[2] - bb[0]) - 20
        ly = y + (avatar.height / 2 + 8 if avatar is not None else -13)
        d.text((lx, ly), label, font=F_TAG, fill=(TEXT_MID[0], TEXT_MID[1], TEXT_MID[2], int(255 * clamp01(alpha))))

def render_frame(idx):
    t = idx / FPS
    img = BG_IMG.copy().convert("RGBA")
    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    # ------------------------------------------------------------------
    # ACT 0 (0.00 - 0.82s): Power-outage cold open on real crimson drop
    # Arcs fade to #8A1E30 glass trace over crimson gradient (no black holes)
    # ------------------------------------------------------------------
    if t < 0.88:
        outer_a = 1.0 - ease_out_cubic(seg(t, 0.06, 0.16))
        inner_a = 1.0 - ease_out_cubic(seg(t, 0.21, 0.31))
        dot_a = 1.0 - ease_out_cubic(seg(t, 0.36, 0.46))
        if t >= 0.82:
            # Flash center dot white on exact Resonance 10.90s drop!
            dot_a = 1.0
        drop_fade = 1.0 - ease_out_cubic(seg(t, 0.82, 0.88))
        ic = make_drop_with_arcs(250, outer_a, inner_a, dot_a, drop_fade, with_box=True)
        layer.alpha_composite(ic, (W // 2 - 125, H // 2 - 125))
        if t >= 0.82:
            rp = seg(t, 0.82, 1.35)
            draw_radar_ring(layer, W / 2, H / 2 + 24, lerp(10, 140, ease_out_cubic(rp)), 2.2, 1.0)

    # ------------------------------------------------------------------
    # ACT 1 (0.82 - 3.52s): The Room Wakes In Place
    # Real green Online dot of Pixel 9 lights FIRST at 1.27s (exact eighth!)
    # ------------------------------------------------------------------
    if 0.82 <= t < 3.60:
        fade_out = 1.0 - ease_in_out(seg(t, 3.22, 3.55))
        # Center ping expanding across entire dark room
        rp = seg(t, 0.82, 2.35)
        draw_radar_ring(layer, W / 2, H / 2, lerp(16, 1180, ease_out_cubic(rp)), 2.0, (1.0 - rp * 0.72) * fade_out)
        # Subtle center dot heartbeat
        dot_a = (1.0 - seg(t, 0.82, 1.9)) * fade_out
        if dot_a > 0.01:
            d.ellipse([W/2 - 6, H/2 - 6, W/2 + 6, H/2 + 6], fill=(255, 255, 255, int(255 * dot_a)))

        # Pixel 9 wakes FIRST at 1.27s (left side, pulled inward for tight room framing)
        p_in = ease_out_cubic(seg(t, 1.27, 1.65))
        px_x, px_y = 390, 440
        paste_alpha(layer, PEER_PIXEL_WAKE, px_x, px_y, p_in * fade_out)
        if 1.27 <= t < 1.95:
            # Tiny green ring right around Pixel 9's real online dot first!
            gp = seg(t, 1.27, 1.72)
            draw_radar_ring(layer, px_x + 62, px_y + 64, lerp(8, 52, ease_out_cubic(gp)), 2.0, (1.0 - gp) * 0.9, ONLINE)

        # Living Room Tab wakes lower-left at 1.72s
        l_in = ease_out_cubic(seg(t, 1.72, 2.10))
        paste_alpha(layer, PEER_TAB_WAKE, 390, 558, l_in * fade_out)

        # You · Linux wakes right at 2.17s
        y_in = ease_out_cubic(seg(t, 2.17, 2.55))
        draw_edge_dot(layer, 1460, 520, avatar=None, label="You · Linux", alpha=y_in * fade_out, active=0.85)

        # Single plain English line
        ca = ease_out_cubic(seg(t, 1.00, 1.40)) * fade_out
        draw_center_text(layer, "When internet drops, Wi-Fi still works", 148, F_COPY, TEXT_HI, ca, lerp(14, 0, ease_out_cubic(seg(t, 1.00, 1.40))))

    # ------------------------------------------------------------------
    # ACT 2 (3.52 - 7.12s): Full Real Purple Bubble Wipe + Recursive Match-Cut
    # Continuous ring glides straight onto printed drop (837.6, 332.4) at 5.32s!
    # ------------------------------------------------------------------
    if 3.45 <= t < 7.18:
        ein = ease_out_cubic(seg(t, 3.52, 3.85))
        eout = 1.0 - ease_in_out(seg(t, 6.75, 7.15))
        a = ein * eout
        # Subtle breathing 2.2% scale push
        sc = lerp(1.0, 1.024, seg(t, 3.52, 7.12))
        bw, bh = int(HERO_BUBBLE.width * sc), int(HERO_BUBBLE.height * sc)
        bx = (W - bw) / 2.0
        by = 560 - bh / 2.0
        b_img = HERO_BUBBLE.resize((bw, bh), Image.LANCZOS)

        # Continuous downward matte wipe (zero split, zero teleport!)
        wipe_p = ease_out_cubic(seg(t, 3.52, 4.95))
        vis_h = int(bh * wipe_p)
        if vis_h > 2:
            crop_b = b_img.crop((0, 0, bw, vis_h))
            paste_alpha(layer, crop_b, bx, by, a)

        # Exact screen coordinates of printed drop inside the link preview card
        drop_sx = bx + HERO_DROP_REL_X * sc
        drop_sy = by + HERO_DROP_REL_Y * sc

        # Persistent edge anchors (avoid duplicating avatar letters)
        draw_edge_dot(layer, 145, 455, avatar=AVATAR_P, label="Pixel 9", alpha=0.60 * a, active=1.0 - seg(t, 3.52, 4.42))
        draw_edge_dot(layer, 145, 585, avatar=AVATAR_L, label="Tab", alpha=0.50 * a)
        draw_edge_dot(layer, 1775, 520, avatar=None, label="You · Linux", alpha=0.55 * a)

        # Continuous radar ring trajectory: P -> glides onto exact printed drop -> locks -> breaks out!
        if t < 4.42:
            p = ease_in_out(seg(t, 3.52, 4.42))
            rcx = lerp(145, drop_sx, p)
            rcy = lerp(455, drop_sy, p)
            rr = lerp(22, 160, ease_out_cubic(seg(t, 3.52, 4.05)))
            rr = lerp(rr, 40.7 * sc, ease_in_out(seg(t, 4.05, 4.42)))
            draw_radar_ring(layer, rcx, rcy, rr, 2.0, 0.85 * a)
        elif t < 5.77:
            # Luminous lock right onto exact printed card drop rings (36.25px and 52.75px * 1.48 * sc)
            lock_p = ease_out_cubic(seg(t, 4.42, 5.18))
            rr = lerp(40.7 * sc, 53.7 * sc, lock_p)
            draw_radar_ring(layer, drop_sx, drop_sy, rr, 2.8, 1.0 * a, color=(238, 66, 92))
            if t >= 4.95:
                outer_a = ease_out_cubic(seg(t, 4.95, 5.26))
                draw_radar_ring(layer, drop_sx, drop_sy, 78.1 * sc, 2.0, 0.88 * outer_a * a, color=(224, 52, 78))
        else:
            # BREAKOUT at 5.77s (with Joseph Sardin CC0 air pass!)
            bp = seg(t, 5.77, 7.12)
            rr = lerp(53.7 * sc, 1280, ease_out_cubic(bp))
            draw_radar_ring(layer, drop_sx, drop_sy, rr, 2.4, (1.0 - bp * 0.65) * eout)

        # Copy swaps cleanly on exact same baseline with crisp full alpha at 5.32s
        if t < 5.14:
            ca1 = ease_out_cubic(seg(t, 3.58, 3.92)) * (1.0 - seg(t, 4.92, 5.14))
            draw_center_text(layer, "Replies, read receipts, and reactions stay local", 136, F_COPY, TEXT_HI, ca1)
        else:
            ca2 = ease_out_cubic(seg(t, 5.14, 5.30)) * eout
            draw_center_text(layer, "Links fetch previews when online", 136, F_COPY, TEXT_HI, ca2)

    # ------------------------------------------------------------------
    # ACT 3 (7.12 - 11.62s): Persistent Mesh Ping-Pong (4 intact 1.22x cards)
    # P & L stacked LEFT, You · Linux RIGHT; all 4 fade BEFORE 11.62s UDP line!
    # ------------------------------------------------------------------
    if 7.08 <= t < 11.65:
        ein = ease_out_cubic(seg(t, 7.12, 7.45))
        recede = 1.0 - ease_in_out(seg(t, 11.17, 11.62))
        a = ein * recede
        draw_center_text(layer, "Send files and voice notes straight over Wi-Fi", 122, F_COPY, TEXT_HI, a)

        # Persistent mesh anchors
        p_act = max(0.0, 1.0 - seg(t, 7.12, 7.80))
        l_act = max(0.0, 1.0 - seg(t, 8.92, 9.60)) if t >= 8.92 else 0.0
        y_act = 0.0
        if 8.02 <= t < 8.70: y_act = 1.0 - seg(t, 8.02, 8.70)
        if 9.82 <= t < 10.50: y_act = max(y_act, 1.0 - seg(t, 9.82, 10.50))

        # Subtle lingering Wi-Fi mesh arcs drawn FIRST (behind avatars, labels, and cards!)
        def draw_mesh_curve(p0, p1, c_dy, alpha_c):
            if alpha_c <= 0.005:
                return
            pts = []
            mx, my = (p0[0] + p1[0]) * 0.5, (p0[1] + p1[1]) * 0.5 + c_dy
            for i in range(33):
                u = i / 32.0
                inv = 1.0 - u
                x = inv * inv * p0[0] + 2 * inv * u * mx + u * u * p1[0]
                y = inv * inv * p0[1] + 2 * inv * u * my + u * u * p1[1]
                pts.append((x, y))
            col = (RING_RED[0], RING_RED[1], RING_RED[2], int(255 * clamp01(alpha_c)))
            d.line(pts, fill=col, width=2)

        for t_tr, p0, p1, c_dy in [
            (7.12, (285, 420), (1635, 595), -88),
            (8.02, (1635, 595), (285, 420), -12),
            (8.92, (285, 650), (1635, 595), 88),
            (9.82, (1635, 595), (285, 650), 16),
        ]:
            if t >= t_tr:
                age = t - t_tr
                fade_tr = 0.22 + 0.26 * max(0.0, 1.0 - age / 0.85)
                draw_mesh_curve(p0, p1, c_dy, fade_tr * recede)

        # Draw crisp subtle backing pill behind "You · Linux" so curves never strike through letters
        bb_y = d.textbbox((0, 0), "You · Linux", font=F_TAG)
        yl_w = bb_y[2] - bb_y[0]
        d.rounded_rectangle([1635 - yl_w - 28, 578, 1635 - 12, 612], radius=8, fill=(BG[0], BG[1], BG[2], int(225 * a)))

        draw_edge_dot(layer, 285, 420, avatar=AVATAR_P, label="Pixel 9", alpha=0.88 * a, active=p_act)
        draw_edge_dot(layer, 285, 650, avatar=AVATAR_L, label="Tab", alpha=0.88 * a, active=l_act)
        draw_edge_dot(layer, 1635, 595, avatar=None, label="You · Linux", alpha=0.88 * a, active=y_act)

        # Stack 4 real intact cards cleanly pulled ~115px inward to tighten the center canyon
        items = [
            (7.12, CARD_APK,   "left",  (285, 420), 405, 290),
            (8.02, CARD_PDF,   "right", (1635, 595), W - 405 - CARD_PDF.width, 415),
            (8.92, CARD_ZIP,   "left",  (285, 650), 405, 540),
            (9.82, CARD_VOICE, "right", (1635, 595), W - 405 - CARD_VOICE.width, 675),
        ]
        for t0, card, side, origin, tx, ty in items:
            if t < t0:
                continue
            rp = seg(t, t0, t0 + 0.72)
            draw_radar_ring(layer, origin[0], origin[1], lerp(12, 420, ease_out_cubic(rp)), 2.0, (1.0 - rp) * 0.85 * recede)
            cp = ease_out_quint(seg(t, t0 + 0.04, t0 + 0.50))
            dx = lerp(-60 if side == "left" else 60, 0, cp)
            paste_alpha(layer, card, tx + dx, ty, cp * recede)

    # ------------------------------------------------------------------
    # ACT 4 (11.62 - 15.22s): Two Dots Connect -> Glass Call Card (v0.6.0 GONE)
    # ------------------------------------------------------------------
    if 11.60 <= t < 15.28:
        eout = 1.0 - ease_in_out(seg(t, 14.85, 15.25))
        if t < 12.10:
            lp = ease_in_out(seg(t, 11.62, 12.07))
            px = lerp(165, W / 2, lp)
            yx = lerp(1755, W / 2, lp)
            d.line([(px, 540), (yx, 540)], fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(190 * eout)), width=2)
            draw_edge_dot(layer, px, 540, avatar=AVATAR_P, label="", alpha=eout, active=1.0)
            draw_edge_dot(layer, yx, 540, avatar=None, label="", alpha=eout, active=1.0)
        else:
            cp = ease_out_quint(seg(t, 12.07, 12.52))
            sc = lerp(0.96, 1.02, seg(t, 12.07, 15.22))
            cw, ch = int(CALL_CARD.width * sc), int(CALL_CARD.height * sc)
            c_img = CALL_CARD.resize((cw, ch), Image.LANCZOS)
            paste_alpha(layer, c_img, (W - cw) / 2, 560 - ch / 2, cp * eout)
            # Subtle single ping radiating from call card center on connect
            rp = seg(t, 12.07, 13.05)
            draw_radar_ring(layer, W / 2, 560, lerp(80, 760, ease_out_cubic(rp)), 2.0, (1.0 - rp) * 0.65 * eout)

        ca = ease_out_cubic(seg(t, 11.72, 12.12)) * eout
        draw_center_text(layer, "Voice calls run peer to peer over UDP", 132, F_COPY, TEXT_HI, ca)

    # ------------------------------------------------------------------
    # ACT 5 (15.22 - 18.82s): Option A — Full Real Window + Diagonal Focus Spotlight
    # Wi-Fi Room header (top chat) glides diagonally down-left across peer rows
    # to Device IP + Add (bottom-left sidebar)!
    # ------------------------------------------------------------------
    if 15.18 <= t < 18.88:
        ein = ease_out_cubic(seg(t, 15.22, 15.62))
        eout = 1.0 - ease_in_out(seg(t, 18.42, 18.85))
        a = ein * eout
        wx = (W - FULL_WIN_130.width) // 2
        wy = 152
        # Full crisp real window at 1.30x native, 152px clean sky above titlebar!
        paste_alpha(layer, FULL_WIN_130, wx, wy, a)

        # Diagonal focus box inside window coords (converted from linux_chat.png minus (26,23) * 1.30)
        def to_scr(x0, y0, x1, y1):
            return (
                wx + (x0 - 26) * 1.30,
                wy + (y0 - 23) * 1.30,
                wx + (x1 - 26) * 1.30,
                wy + (y1 - 23) * 1.30,
            )
        hdr_box = to_scr(276, 74, 568, 127)
        ip_box = to_scr(36, 636, 268, 691)
        gp = ease_in_out(seg(t, 16.72, 17.32))
        fx0, fy0 = lerp(hdr_box[0], ip_box[0], gp), lerp(hdr_box[1], ip_box[1], gp)
        fx1, fy1 = lerp(hdr_box[2], ip_box[2], gp), lerp(hdr_box[3], ip_box[3], gp)

        # Soft focus dim mask everywhere outside active spotlight box
        dim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        dd = ImageDraw.Draw(dim)
        dd.rounded_rectangle([wx, wy, wx + FULL_WIN_130.width, wy + FULL_WIN_130.height], radius=16, fill=(10, 9, 12, int(148 * a)))
        # Punch crisp clear hole for active focus region
        hole = Image.new("L", (W, H), 255)
        ImageDraw.Draw(hole).rounded_rectangle([fx0 - 4, fy0 - 4, fx1 + 4, fy1 + 4], radius=14, fill=0)
        dim_a = np.array(dim)
        dim_a[:, :, 3] = (dim_a[:, :, 3].astype(np.float32) * (np.array(hole, dtype=np.float32) / 255.0)).astype(np.uint8)
        layer.alpha_composite(Image.fromarray(dim_a, "RGBA"))
        # Thin crimson hairline frame around active spotlight
        ImageDraw.Draw(layer).rounded_rectangle(
            [fx0 - 4, fy0 - 4, fx1 + 4, fy1 + 4], radius=14,
            outline=(RING_RED[0], RING_RED[1], RING_RED[2], int(235 * a)), width=2,
        )

        # Clean copy strip pinned in unobstructed sky above window (ends ~120px vs window y=152)
        if t < 17.02:
            c1 = ease_out_cubic(seg(t, 15.28, 15.62)) * (1.0 - seg(t, 16.75, 17.02))
            draw_center_text(layer, "Under 3 MB in the background", 26, F_COPY, TEXT_HI, c1)
            draw_center_text(layer, "Unencrypted LAN for trusted Wi-Fi", 92, F_SUB, TEXT_MID, c1)
        else:
            c2 = ease_out_cubic(seg(t, 17.02, 17.36)) * eout
            draw_center_text(layer, "No account needed. Enter a device IP", 26, F_COPY, TEXT_HI, c2)
            draw_center_text(layer, "Linux GTK3 and Android arm64", 92, F_SUB, TEXT_MID, c2)

    # ------------------------------------------------------------------
    # ACT 6 (18.82 - 24.00s): Reverse Echo -> Drop Lockup (2.93s Hold)
    # ------------------------------------------------------------------
    if t >= 18.82:
        if t < 19.72:
            cp = ease_in_out(seg(t, 18.82, 19.72))
            rr = lerp(1100, 6, cp)
            draw_radar_ring(layer, W / 2, H / 2, rr, 2.2, 0.92)
            d.ellipse([W/2 - 6, H/2 - 6, W/2 + 6, H/2 + 6], fill=(255, 255, 255, int(255 * cp)))
        else:
            # Drop resolves & 3 white arcs light back up dot -> inner -> outer
            drop_a = ease_out_cubic(seg(t, 19.72, 20.17))
            dot_a = ease_out_cubic(seg(t, 19.92, 20.22))
            inner_a = ease_out_cubic(seg(t, 20.32, 20.62))
            outer_a = ease_out_cubic(seg(t, 20.72, 21.02))

            # Shift icon left smoothly for side-by-side optical lockup
            shift_p = ease_out_quint(seg(t, 20.45, 21.07))
            ic_sz = int(lerp(230, 176, shift_p))
            ic = make_drop_with_arcs(ic_sz, outer_a, inner_a, dot_a, drop_a, with_box=True)

            bb = d.textbbox((0, 0), "Bloodlan", font=F_BRAND)
            tw = bb[2] - bb[0]
            lockup_w = 176 + 34 + tw
            final_ix = (W - lockup_w) / 2.0
            cur_ix = lerp(W / 2.0 - ic_sz / 2.0, final_ix, shift_p)
            cur_iy = lerp(H / 2.0 - ic_sz / 2.0 - 20, 392, shift_p)
            layer.alpha_composite(ic, (int(round(cur_ix)), int(round(cur_iy))))

            wa = ease_out_cubic(seg(t, 20.55, 21.07))
            d.text((final_ix + 210, 412), "Bloodlan", font=F_BRAND, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255 * wa)))

            ma = ease_out_cubic(seg(t, 20.80, 21.25))
            draw_center_text(layer, "v0.5.0  ·  Linux and Android  ·  Apache-2.0", 626, F_BRAND_META, LAVENDER, ma)
            draw_center_text(layer, "github.com/Faint6005/bloodlan", 678, F_SUB, TEXT_MID, ma * 0.92)
            # Readable 20px CC BY 4.0 credit footer!
            draw_center_text(
                layer,
                'Music: "Resonance" by Scott Buckley (CC BY 4.0)  ·  SFX: Kenney (CC0) and Joseph Sardin (CC0)',
                998, F_CREDIT, CREDIT_COL, ma * 0.92,
            )

    img = Image.alpha_composite(img, layer).convert("RGB")
    return img

def render_frame_bytes(idx):
    return render_frame(idx).tobytes()

def load_audio_mono_or_stereo(path, sr=48000, start=0.0, dur=None):
    cmd = ["ffmpeg", "-loglevel", "error"]
    if start > 0:
        cmd += ["-ss", f"{start:.4f}"]
    cmd += ["-i", path]
    if dur is not None:
        cmd += ["-t", f"{dur:.4f}"]
    cmd += ["-ar", str(sr), "-ac", "2", "-f", "f32le", "-"]
    raw = subprocess.check_output(cmd)
    arr = np.frombuffer(raw, dtype=np.float32).reshape(-1, 2).copy()
    return arr

def add_sfx(mix, clip, at_sec, gain=1.0, pan=0.0, sr=48000, reverse=False, max_dur=None, fade_out_ms=15.0):
    if reverse:
        clip = clip[::-1].copy()
    if max_dur is not None:
        clip = clip[:int(max_dur * sr)].copy()
    if len(clip) == 0:
        return
    fo = min(len(clip), int(fade_out_ms * sr / 1000.0))
    if fo > 1:
        env = np.linspace(1.0, 0.0, fo, dtype=np.float32)[:, None]
        clip = clip.copy()
        clip[-fo:] *= env
    i0 = int(round(at_sec * sr))
    if i0 < 0:
        clip = clip[-i0:]
        i0 = 0
    i1 = min(len(mix), i0 + len(clip))
    if i1 <= i0:
        return
    c = clip[:i1 - i0]
    mono = c.mean(axis=1)
    lg = math.cos((pan + 1.0) * math.pi / 4.0) * gain * 1.414
    rg = math.sin((pan + 1.0) * math.pi / 4.0) * gain * 1.414
    mix[i0:i1, 0] += mono * lg
    mix[i0:i1, 1] += mono * rg

def build_audio(wav_out):
    sr = 48000
    n = int(DUR * sr)
    mix = np.zeros((n, 2), dtype=np.float32)

    res_mp3 = os.path.join(ASSETS, "resonance.mp3")
    whoosh_mp3 = os.path.join(ASSETS, "whoosh.mp3")
    tick_ogg = os.path.join(ASSETS, "tick.ogg")
    pop_ogg = os.path.join(ASSETS, "pop.ogg")
    chime_ogg = os.path.join(ASSETS, "chime.ogg")

    # Music: Scott Buckley "Resonance" starts EXACTLY at measured 10.90s drop -> placed at video 0.82s!
    # True silence from 0.00 - 0.81s!
    music = load_audio_mono_or_stereo(res_mp3, sr=sr, start=10.90, dur=DUR - 0.82)
    i0 = int(round(0.82 * sr))
    mlen = min(len(music), n - i0)
    music_seg = music[:mlen].copy()
    # Gentle 12ms micro-fade-in (avoid click on entry) and smooth 2.6s tail fade
    fi = int(0.012 * sr)
    music_seg[:fi] *= np.linspace(0.0, 1.0, fi, dtype=np.float32)[:, None]
    ft = int(2.6 * sr)
    music_seg[-ft:] *= np.linspace(1.0, 0.0, ft, dtype=np.float32)[:, None]
    mix[i0:i0 + mlen] += music_seg * 0.82

    # Real Kenney CC0 UI ticks/pops/chimes + Joseph Sardin CC0 air pass
    tick = load_audio_mono_or_stereo(tick_ogg, sr=sr) if os.path.exists(tick_ogg) else np.zeros((0, 2), np.float32)
    pop = load_audio_mono_or_stereo(pop_ogg, sr=sr) if os.path.exists(pop_ogg) else np.zeros((0, 2), np.float32)
    chime = load_audio_mono_or_stereo(chime_ogg, sr=sr) if os.path.exists(chime_ogg) else np.zeros((0, 2), np.float32)
    whoosh = load_audio_mono_or_stereo(whoosh_mp3, sr=sr) if os.path.exists(whoosh_mp3) else np.zeros((0, 2), np.float32)

    # Opening 3 descending arc ticks (strictly tapered to silence by 0.50s!)
    add_sfx(mix, tick, 0.08, gain=0.40, pan=0.0, max_dur=0.10, fade_out_ms=25)
    add_sfx(mix, tick, 0.23, gain=0.32, pan=0.0, max_dur=0.10, fade_out_ms=25)
    add_sfx(mix, tick, 0.38, gain=0.26, pan=0.0, max_dur=0.10, fade_out_ms=28)

    # Ping drop + waking peers
    add_sfx(mix, chime, 0.82, gain=0.48, pan=0.0, fade_out_ms=40)
    add_sfx(mix, pop, 1.27, gain=0.32, pan=-0.50)
    add_sfx(mix, pop, 1.72, gain=0.30, pan=-0.35)
    add_sfx(mix, pop, 2.17, gain=0.26, pan=0.50)

    # Match-cut breakout air pass at 5.77s
    add_sfx(mix, whoosh, 5.65, gain=0.40, pan=0.0, max_dur=0.85, fade_out_ms=60)

    # 4 packet ping-pong clicks panned to exact sender positions
    add_sfx(mix, pop, 7.12, gain=0.35, pan=-0.50)
    add_sfx(mix, pop, 8.02, gain=0.35, pan=0.50)
    add_sfx(mix, pop, 8.92, gain=0.35, pan=-0.45)
    add_sfx(mix, pop, 9.82, gain=0.35, pan=0.50)

    # Call connect chime
    add_sfx(mix, chime, 12.07, gain=0.32, pan=0.0, fade_out_ms=40)

    # Reversed Joseph Sardin air pass pulling inward (18.82 - 19.72s) with 20ms taper!
    add_sfx(mix, whoosh, 18.82, gain=0.38, pan=0.0, reverse=True, max_dur=0.90, fade_out_ms=20)
    add_sfx(mix, chime, 19.72, gain=0.45, pan=0.0, fade_out_ms=80)
    add_sfx(mix, tick, 20.17, gain=0.22, pan=0.0, max_dur=0.10)
    add_sfx(mix, tick, 20.62, gain=0.26, pan=0.0, max_dur=0.10)
    add_sfx(mix, tick, 21.02, gain=0.30, pan=0.0, max_dur=0.12)

    # Hard-enforce true dead silence 0.52s - 0.81s (safety against any reverb tail)
    mix[int(0.52 * sr):int(0.815 * sr)] = 0.0

    # Gentle safety normalize before two-pass ffmpeg loudnorm
    peak = max(1e-6, float(np.max(np.abs(mix))))
    if peak > 0.92:
        mix *= (0.92 / peak)

    inter = np.clip(mix * 32767.0, -32767, 32767).astype(np.int16)
    with wave.open(wav_out, "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        wf.writeframes(inter.tobytes())

def two_pass_loudnorm(wav_in, wav_out):
    # Pass 1: measure
    p1 = subprocess.run([
        "ffmpeg", "-y", "-i", wav_in,
        "-af", "loudnorm=I=-14.5:TP=-1.2:LRA=11:print_format=json",
        "-f", "null", "-",
    ], capture_output=True, text=True, check=True)
    m = re.search(r"\{[\s\S]*?\}", p1.stderr)
    if not m:
        subprocess.run(["cp", wav_in, wav_out], check=True)
        return
    import json
    stats = json.loads(m.group(0))
    af = (
        f"loudnorm=I=-14.5:TP=-1.2:LRA=11:"
        f"measured_I={stats['input_i']}:"
        f"measured_TP={stats['input_tp']}:"
        f"measured_LRA={stats['input_lra']}:"
        f"measured_thresh={stats['input_thresh']}:"
        f"offset={stats['target_offset']}:linear=true"
    )
    subprocess.run([
        "ffmpeg", "-y", "-loglevel", "error", "-i", wav_in,
        "-af", af, "-ar", "48000", "-ac", "2", wav_out,
    ], check=True)

def save_proofs():
    times = [0.40, 2.35, 5.32, 5.85, 10.72, 12.52, 16.12, 17.90, 22.50]
    thumbs_360 = []
    for ts in times:
        im = render_frame(int(round(ts * FPS)))
        if ts in (5.32, 10.72, 16.12, 17.90, 22.50):
            im.save(os.path.join(OUT_DIR, f"proof_{ts:.2f}s.png"))
        thumbs_360.append((ts, im.resize((360, 202), Image.LANCZOS)))
    # 3x3 mobile-width (360px) legibility check sheet
    sheet = Image.new("RGB", (360 * 3, 202 * 3), (8, 8, 10))
    sd = ImageDraw.Draw(sheet)
    for k, (ts, im) in enumerate(thumbs_360):
        x, y = (k % 3) * 360, (k // 3) * 202
        sheet.paste(im, (x, y))
        sd.rectangle([x + 4, y + 4, x + 66, y + 24], fill=(0, 0, 0))
        sd.text((x + 8, y + 7), f"{ts:.2f}s", fill=(255, 255, 255))
    out_p = os.path.join(OUT_DIR, "mobile_360_sheet.png")
    sheet.save(out_p)
    print("Saved proofs:", out_p)

def main():
    if "--proofs" in sys.argv:
        save_proofs()
        return

    raw_wav = os.path.join(OUT_DIR, "mix_raw.wav")
    norm_wav = os.path.join(OUT_DIR, "mix_norm.wav")
    mp4_path = os.path.join(OUT_DIR, "bloodlan-promo.mp4")

    print("Building audio mix (Resonance + Kenney CC0 + Joseph Sardin CC0)...")
    build_audio(raw_wav)
    print("Running two-pass FFmpeg loudnorm (-14.5 LUFS, -1.2 dBTP)...")
    two_pass_loudnorm(raw_wav, norm_wav)

    print(f"Rendering {N_FRAMES} frames at {W}x{H} @ {FPS}fps...")
    ff = subprocess.Popen([
        "ffmpeg", "-y", "-loglevel", "error",
        "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
        "-i", norm_wav,
        "-c:v", "libx264", "-preset", "medium", "-crf", "17", "-pix_fmt", "yuv420p",
        "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709",
        "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
        "-movflags", "+faststart",
        mp4_path,
    ], stdin=subprocess.PIPE)

    with ProcessPoolExecutor(max_workers=os.cpu_count() or 2) as ex:
        batch = 48
        for start in range(0, N_FRAMES, batch):
            idxs = list(range(start, min(N_FRAMES, start + batch)))
            for raw in ex.map(render_frame_bytes, idxs):
                ff.stdin.write(raw)
            if (start // batch) % 5 == 0:
                print(f"  progress: {min(N_FRAMES, start + batch)}/{N_FRAMES}")
    ff.stdin.close()
    rc = ff.wait()
    if rc != 0:
        sys.exit(rc)

    save_proofs()
    print("Done:", mp4_path, os.path.getsize(mp4_path), "bytes")

if __name__ == "__main__":
    main()
