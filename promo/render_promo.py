#!/usr/bin/env python3
"""
Bloodlan v0.5.0 launch promo renderer (1920x1080 @ 60 fps, 24.0 s = 1440 frames).
Renders all frames in Python (Pillow + NumPy) with synthesized beat-locked audio
and pipes straight to FFmpeg H.264 Rec.709 yuv420p. Designed for GitHub Actions.
"""
import math
import os
import subprocess
import sys
import wave
import struct
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter

W, H = 1920, 1080
FPS = 60
DUR = 24.0
N_FRAMES = int(FPS * DUR)
OUT_DIR = os.environ.get("OUT_DIR", "promo_out")
os.makedirs(OUT_DIR, exist_ok=True)

# Exact Bloodlan palette
BG_DARK = (17, 14, 19)       # #110E13
BG_TOP = (30, 19, 24)        # #1E1318
SURF_LOW = (25, 23, 28)      # #19171C
SURF = (32, 30, 37)          # #201E25
SURF_HI = (42, 38, 49)       # #2A2631
OUTLINE = (54, 48, 66)       # #363042
TEXT_HI = (240, 236, 248)    # #F0ECF8
TEXT_MID = (164, 159, 176)   # #A49FB0
LAVENDER = (191, 166, 242)   # #BFA6F2
VIOLET = (67, 43, 115)       # #432B73
CRIMSON_HI = (235, 59, 83)   # #EB3B53
CRIMSON_LO = (150, 26, 47)   # #961A2F
ONLINE = (56, 201, 118)      # #38C976
SEEN_CYAN = (142, 227, 255)  # #8EE3FF
APK_GREEN = (29, 87, 64)     # #1D5740
PDF_RED = (107, 38, 50)      # #6B2632
ZIP_AMBER = (92, 67, 25)     # #5C4319
WHITE = (255, 255, 255)

FONT_CANDS_BOLD = [
    "/usr/share/fonts/truetype/inter/Inter-Bold.ttf",
    "/usr/share/fonts/opentype/inter/Inter-Bold.otf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
]
FONT_CANDS_MED = [
    "/usr/share/fonts/truetype/inter/Inter-Medium.ttf",
    "/usr/share/fonts/opentype/inter/Inter-Medium.otf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
]

def pick_font(cands, size):
    for p in cands:
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()

F_HERO = pick_font(FONT_CANDS_BOLD, 88)
F_TITLE = pick_font(FONT_CANDS_BOLD, 66)
F_SUB = pick_font(FONT_CANDS_MED, 34)
F_CARD_T = pick_font(FONT_CANDS_BOLD, 30)
F_CARD_M = pick_font(FONT_CANDS_MED, 24)
F_MSG = pick_font(FONT_CANDS_MED, 26)
F_SMALL = pick_font(FONT_CANDS_MED, 20)
F_BADGE = pick_font(FONT_CANDS_BOLD, 24)
F_BIG_STAT = pick_font(FONT_CANDS_BOLD, 76)
F_STAT_LBL = pick_font(FONT_CANDS_MED, 26)
F_BRAND = pick_font(FONT_CANDS_BOLD, 128)
F_BRAND_SUB = pick_font(FONT_CANDS_MED, 30)

# Easing helpers
def clamp01(x): return 0.0 if x < 0.0 else (1.0 if x > 1.0 else x)
def ease_out_cubic(x):
    x = clamp01(x)
    return 1.0 - (1.0 - x) ** 3
def ease_out_quint(x):
    x = clamp01(x)
    return 1.0 - (1.0 - x) ** 5
def ease_in_out(x):
    x = clamp01(x)
    return 3*x*x - 2*x*x*x
def ease_out_back(x):
    x = clamp01(x)
    c1, c3 = 1.70158, 2.70158
    return 1.0 + c3 * (x - 1.0)**3 + c1 * (x - 1.0)**2
def lerp(a, b, t): return a + (b - a) * t
def seg(t, t0, t1): return clamp01((t - t0) / max(1e-6, t1 - t0))

# Precompute smooth background gradient once
def make_bg():
    yy = np.linspace(0, 1, H)[:, None]
    xx = np.linspace(0, 1, W)[None, :]
    d = np.clip((xx * 0.55 + yy * 0.45), 0, 1)
    # Subtle radial warm crimson glow at center-top
    rx = (xx - 0.5) * 1.4
    ry = (yy - 0.46) * 1.4
    glow = np.exp(-(rx*rx + ry*ry) * 3.8)
    r = BG_TOP[0] * (1 - d) + BG_DARK[0] * d + glow * 26
    g = BG_TOP[1] * (1 - d) + BG_DARK[1] * d + glow * 7
    b = BG_TOP[2] * (1 - d) + BG_DARK[2] * d + glow * 13
    arr = np.stack([np.clip(r,0,255), np.clip(g,0,255), np.clip(b,0,255)], axis=-1).astype(np.uint8)
    return Image.fromarray(arr, mode="RGB")

BG_IMG = make_bg()

def draw_round_arc(draw, cx, cy, r, a0, a1, width, color):
    draw.arc([cx - r, cy - r, cx + r, cy + r], start=a0, end=a1, fill=color, width=width)
    rmid = r - width / 2.0
    cap_r = width / 2.0
    for deg in (a0, a1):
        rad = math.radians(deg)
        px = cx + rmid * math.cos(rad)
        py = cy + rmid * math.sin(rad)
        draw.ellipse([px - cap_r, py - cap_r, px + cap_r, py + cap_r], fill=color)

def make_bloodlan_icon(sz, with_box=True):
    S = sz * 2
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    pad = int(S * 0.04)
    if with_box:
        mask = Image.new("L", (S, S), 0)
        ImageDraw.Draw(mask).rounded_rectangle([pad, pad, S - pad, S - pad], radius=int(S * 0.22), fill=255)
        yy = np.linspace(0, 1, S)[:, None]
        xx = np.linspace(0, 1, S)[None, :]
        t = np.clip((xx + yy) * 0.5, 0, 1)
        arr = np.zeros((S, S, 4), dtype=np.uint8)
        arr[:,:,0] = (34 + (17 - 34) * t).astype(np.uint8)
        arr[:,:,1] = (21 + (13 - 21) * t).astype(np.uint8)
        arr[:,:,2] = (26 + (19 - 26) * t).astype(np.uint8)
        arr[:,:,3] = 255
        img.paste(Image.fromarray(arr, "RGBA"), (0, 0), mask)
        d.rounded_rectangle([pad, pad, S - pad, S - pad], radius=int(S * 0.22), outline=(86, 42, 54, 255), width=max(2, int(S * 0.015)))

    cx = S / 2.0
    cy = S * (0.62 if with_box else 0.64)
    r = S * (0.24 if with_box else 0.30)
    top_y = S * (0.17 if with_box else 0.08)
    dist = cy - top_y
    cos_t = r / dist
    sin_t = math.sqrt(max(0.0, 1.0 - cos_t * cos_t))
    tx_l, tx_r = cx - r * sin_t, cx + r * sin_t
    ty = cy - r * cos_t

    dmask = Image.new("L", (S, S), 0)
    dd = ImageDraw.Draw(dmask)
    dd.ellipse([cx - r, cy - r, cx + r, cy + r], fill=255)
    dd.polygon([(cx, top_y), (tx_l, ty), (tx_r, ty)], fill=255)

    yy = np.linspace(0, 1, S)[:, None]
    t = np.clip((yy * S - top_y) / max(1.0, (cy + r - top_y)), 0, 1)
    darr = np.zeros((S, S, 4), dtype=np.uint8)
    darr[:,:,0] = np.repeat((CRIMSON_HI[0] + (CRIMSON_LO[0] - CRIMSON_HI[0]) * t).astype(np.uint8), S, axis=1)
    darr[:,:,1] = np.repeat((CRIMSON_HI[1] + (CRIMSON_LO[1] - CRIMSON_HI[1]) * t).astype(np.uint8), S, axis=1)
    darr[:,:,2] = np.repeat((CRIMSON_HI[2] + (CRIMSON_LO[2] - CRIMSON_HI[2]) * t).astype(np.uint8), S, axis=1)
    darr[:,:,3] = 255
    img.paste(Image.fromarray(darr, "RGBA"), (0, 0), dmask)

    sw = max(3, int(S * (0.042 if with_box else 0.052)))
    ac_y = cy + r * 0.45
    draw_round_arc(d, cx, ac_y, r * 0.72, 222, 318, sw, (255, 255, 255, 250))
    draw_round_arc(d, cx, ac_y, r * 0.46, 222, 318, sw, (255, 255, 255, 250))
    dr = r * 0.13
    d.ellipse([cx - dr, ac_y - dr - r * 0.06, cx + dr, ac_y + dr - r * 0.06], fill=(255, 255, 255, 255))
    return img.resize((sz, sz), Image.LANCZOS)

ICON_260 = make_bloodlan_icon(260, True)
ICON_190 = make_bloodlan_icon(190, True)
ICON_140 = make_bloodlan_icon(140, True)
DROP_280 = make_bloodlan_icon(280, False)

# Draw centered text with alpha & slight vertical slide
def draw_centered_text(layer, text, y, font, color, alpha=1.0, dy=0):
    if alpha <= 0.01: return
    d = ImageDraw.Draw(layer)
    bb = d.textbbox((0, 0), text, font=font)
    tw = bb[2] - bb[0]
    tx = (W - tw) / 2.0
    col = (color[0], color[1], color[2], int(255 * clamp01(alpha)))
    d.text((tx, y + dy), text, font=font, fill=col)

def draw_rounded_card(d, x0, y0, x1, y1, r, fill, outline=None, width=2, alpha=1.0):
    a = clamp01(alpha)
    fcol = (fill[0], fill[1], fill[2], int((fill[3] if len(fill)==4 else 255) * a))
    ocol = (outline[0], outline[1], outline[2], int((outline[3] if len(outline)==4 else 255) * a)) if outline else None
    d.rounded_rectangle([x0, y0, x1, y1], radius=r, fill=fcol, outline=ocol, width=width)

def draw_heart(d, cx, cy, size, color):
    # Crisp vector heart (zero emoji-font fallback issues!)
    pts = []
    for i in range(40):
        a = (i / 40.0) * math.tau
        x = 16 * (math.sin(a) ** 3)
        y = -(13 * math.cos(a) - 5 * math.cos(2*a) - 2 * math.cos(3*a) - math.cos(4*a))
        pts.append((cx + x * size / 18.0, cy + y * size / 18.0))
    d.polygon(pts, fill=color)

def draw_checkmarks(d, x, y, color, size=10):
    # Two clean crisp vector ticks
    for ox in (0, 9):
        d.line([(x + ox, y + 5), (x + ox + 4, y + 9), (x + ox + 11, y)], fill=color, width=3)

def draw_device_chip(d, x, y, w, h, title, sub, initial, online_t, alpha=1.0):
    draw_rounded_card(d, x, y, x + w, y + h, 24, SURF_LOW, OUTLINE, 2, alpha)
    a = int(255 * clamp01(alpha))
    # Avatar circle
    ax, ay, ar = x + 36, y + (h - 68) // 2, 34
    d.ellipse([ax, ay, ax + 68, ay + 68], fill=(VIOLET[0], VIOLET[1], VIOLET[2], a))
    bb = d.textbbox((0, 0), initial, font=F_CARD_T)
    d.text((ax + 34 - (bb[2]-bb[0])/2, ay + 34 - (bb[3]-bb[1])/2 - 4), initial, font=F_CARD_T, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], a))
    # Online green dot
    if online_t > 0.01:
        dr = int(11 * ease_out_back(online_t))
        dx, dy = ax + 58, ay + 58
        d.ellipse([dx - dr - 3, dy - dr - 3, dx + dr + 3, dy + dr + 3], fill=(SURF_LOW[0], SURF_LOW[1], SURF_LOW[2], a))
        d.ellipse([dx - dr, dy - dr, dx + dr, dy + dr], fill=(ONLINE[0], ONLINE[1], ONLINE[2], a))
    d.text((ax + 90, y + 26), title, font=F_CARD_T, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], a))
    d.text((ax + 90, y + 66), sub, font=F_SMALL, fill=(TEXT_MID[0], TEXT_MID[1], TEXT_MID[2], a))

def draw_ring(d, cx, cy, r, width, color, alpha):
    if alpha <= 0.01 or r <= 4: return
    col = (color[0], color[1], color[2], int(255 * clamp01(alpha)))
    d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=col, width=width)

def render_frame(idx):
    t = idx / FPS
    img = BG_IMG.copy().convert("RGBA")
    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)

    # ---------------------------------------------------------
    # SCENE 1: 0.0 - 2.6 s | Hook: Crimson drop + pulse rings
    # ---------------------------------------------------------
    if t < 2.85:
        fade_out = 1.0 - ease_in_out(seg(t, 2.35, 2.80))
        # Drop lands quickly with spring
        drop_p = ease_out_back(seg(t, 0.0, 0.55))
        scale = lerp(0.55, 1.0, drop_p)
        dy_drop = lerp(-120, 0, ease_out_cubic(seg(t, 0.0, 0.45)))
        # Expanding Wi-Fi pulse rings at impact (0.35s, 0.85s, 1.35s)
        for p0 in (0.32, 0.82, 1.32, 1.82):
            rp = seg(t, p0, p0 + 1.05)
            if 0 < rp < 1:
                rad = lerp(60, 720, ease_out_cubic(rp))
                draw_ring(d, W/2, 460, rad, max(2, int(6 * (1-rp))), CRIMSON_HI if p0 < 1.0 else LAVENDER, (1 - rp) * 0.55 * fade_out)

        sz = max(40, int(240 * scale))
        ic = ICON_260.resize((sz, sz), Image.LANCZOS)
        if fade_out < 0.99:
            arr = np.array(ic)
            arr[:,:,3] = (arr[:,:,3] * fade_out).astype(np.uint8)
            ic = Image.fromarray(arr, "RGBA")
        layer.alpha_composite(ic, (int(W/2 - sz/2), int(460 - sz/2 + dy_drop)))

        # One place to read: No internet. -> Still connected.
        if t < 1.25:
            a1 = ease_out_cubic(seg(t, 0.15, 0.45)) * (1 - seg(t, 1.05, 1.25))
            draw_centered_text(layer, "No internet.", 665, F_HERO, TEXT_MID, a1, lerp(18, 0, ease_out_cubic(seg(t, 0.15, 0.45))))
        else:
            a2 = ease_out_cubic(seg(t, 1.25, 1.50)) * fade_out
            draw_centered_text(layer, "Still connected.", 665, F_HERO, TEXT_HI, a2, lerp(18, 0, ease_out_cubic(seg(t, 1.25, 1.50))))

    # ---------------------------------------------------------
    # SCENE 2: 2.5 - 6.8 s | Discovery + Chat + Seen ticks
    # ---------------------------------------------------------
    if 2.45 <= t < 7.05:
        ein = ease_out_cubic(seg(t, 2.50, 2.95))
        eout = 1.0 - ease_in_out(seg(t, 6.55, 7.00))
        a = ein * eout
        draw_centered_text(layer, "Chat straight over Wi-Fi.", 110, F_TITLE, TEXT_HI, a, lerp(20, 0, ein))
        draw_centered_text(layer, "Automatic discovery on your local network", 192, F_SUB, TEXT_MID, a * 0.92, lerp(16, 0, ein))

        # Two connected device cards
        lx = lerp(160, 290, ease_out_quint(seg(t, 2.65, 3.25)))
        rx = lerp(1240, 1110, ease_out_quint(seg(t, 2.65, 3.25)))
        draw_device_chip(d, lx, 300, 520, 124, "Laptop", "Linux · 192.168.1.39", "L", seg(t, 3.1, 3.45), a)
        draw_device_chip(d, rx, 300, 520, 124, "Phone", "Android · 192.168.1.42", "P", seg(t, 3.2, 3.55), a)

        # Animated signal bridge between devices
        link_p = ease_out_cubic(seg(t, 3.15, 3.70))
        if link_p > 0:
            x0, x1 = lx + 528, rx - 8
            y_mid = 362
            xm = lerp(x0, x1, link_p)
            d.line([(x0, y_mid), (xm, y_mid)], fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(210 * a)), width=4)
            # Moving packet dot
            if t > 3.6:
                pt = ((t - 3.6) * 0.95) % 1.0
                px = lerp(x0, x1, pt)
                d.ellipse([px - 8, y_mid - 8, px + 8, y_mid + 8], fill=(SEEN_CYAN[0], SEEN_CYAN[1], SEEN_CYAN[2], int(255 * a)))

        # Crisp chat window frame below
        cw, ch = 1040, 440
        cx0, cy0 = (W - cw)//2, 485
        chat_a = ease_out_cubic(seg(t, 3.40, 3.85)) * eout
        draw_rounded_card(d, cx0, cy0, cx0 + cw, cy0 + ch, 30, SURF_LOW, OUTLINE, 2, chat_a)
        # Chat header bar
        draw_rounded_card(d, cx0 + 2, cy0 + 2, cx0 + cw - 2, cy0 + 74, 28, SURF, None, 0, chat_a)
        d.text((cx0 + 36, cy0 + 22), "Phone   ·   Online", font=F_CARD_M, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*chat_a)))
        # Messages arriving
        if t > 3.9:
            mp = ease_out_back(seg(t, 3.9, 4.3))
            my = cy0 + 115 + lerp(28, 0, ease_out_cubic(seg(t, 3.9, 4.25)))
            draw_rounded_card(d, cx0 + 40, my, cx0 + 520, my + 74, 22, SURF_HI, None, 0, chat_a * clamp01(mp))
            d.text((cx0 + 68, my + 21), "You on the same Wi-Fi?", font=F_MSG, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*chat_a)))
        if t > 4.6:
            mp = ease_out_back(seg(t, 4.6, 5.0))
            my = cy0 + 215 + lerp(28, 0, ease_out_cubic(seg(t, 4.6, 4.95)))
            draw_rounded_card(d, cx0 + 340, my, cx0 + cw - 40, my + 78, 22, VIOLET, None, 0, chat_a * clamp01(mp))
            d.text((cx0 + 370, my + 23), "Yep. Heading over with the files.", font=F_MSG, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*chat_a)))
            # Receipt switches grey -> bright cyan at 5.55 s
            seen_now = t >= 5.55
            rc = SEEN_CYAN if seen_now else TEXT_MID
            draw_checkmarks(d, cx0 + cw - 92, my + 48, (rc[0], rc[1], rc[2], int(255*chat_a)))
            d.text((cx0 + cw - 158, my + 41), "21:04", font=F_SMALL, fill=(TEXT_MID[0], TEXT_MID[1], TEXT_MID[2], int(255*chat_a)))
            if seen_now:
                sp = seg(t, 5.55, 5.95)
                if sp < 1:
                    draw_ring(d, cx0 + cw - 82, my + 53, lerp(10, 48, sp), 3, SEEN_CYAN, (1 - sp) * 0.7 * chat_a)
                lbl_a = ease_out_cubic(seg(t, 5.58, 5.85)) * eout
                d.text((cx0 + cw - 165, my + 90), "Seen", font=F_SMALL, fill=(SEEN_CYAN[0], SEEN_CYAN[1], SEEN_CYAN[2], int(255*lbl_a)))

    # ---------------------------------------------------------
    # SCENE 3: 6.75 - 11.4 s | Replies, Reactions, Link Previews
    # ---------------------------------------------------------
    if 6.70 <= t < 11.6:
        ein = ease_out_cubic(seg(t, 6.75, 7.15))
        eout = 1.0 - ease_in_out(seg(t, 11.1, 11.55))
        a = ein * eout
        draw_centered_text(layer, "Replies. Reactions. Previews.", 102, F_TITLE, TEXT_HI, a, lerp(20, 0, ein))

        # Left panel: Reply + Reaction bar + pill
        lx, ly, lw, lh = 160, 250, 740, 620
        draw_rounded_card(d, lx, ly, lx + lw, ly + lh, 30, SURF_LOW, OUTLINE, 2, a)
        d.text((lx + 38, ly + 28), "Reactions & Replies", font=F_CARD_M, fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(255*a)))

        # Reply bubble with 3px lavender strip
        rp = ease_out_cubic(seg(t, 7.0, 7.5))
        bx0, by0 = lx + 48, ly + 115 + lerp(24, 0, rp)
        draw_rounded_card(d, bx0, by0, bx0 + 620, by0 + 185, 24, VIOLET, None, 0, a * rp)
        # Quoted card
        draw_rounded_card(d, bx0 + 24, by0 + 22, bx0 + 596, by0 + 96, 12, (88, 63, 140), None, 0, a * rp)
        d.rounded_rectangle([bx0 + 24, by0 + 22, bx0 + 32, by0 + 96], radius=4, fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(255*a*rp)))
        d.text((bx0 + 48, by0 + 30), "Phone", font=F_SMALL, fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(255*a*rp)))
        d.text((bx0 + 48, by0 + 57), "Did you push the latest build?", font=F_SMALL, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(220*a*rp)))
        d.text((bx0 + 26, by0 + 120), "Just dropped v0.5.0 on LAN.", font=F_CARD_T, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*a*rp)))

        # Floating reaction bar (fades out cleanly before grouped pill locks in)
        if 7.6 <= t < 8.48:
            bar_p = ease_out_back(seg(t, 7.6, 7.90)) * (1 - seg(t, 8.20, 8.48))
            bar_w, bar_h = 460, 74
            rx0, ry0 = lx + 140, by0 + 258
            draw_rounded_card(d, rx0, ry0, rx0 + bar_w, ry0 + bar_h, 37, SURF, OUTLINE, 2, a * clamp01(bar_p))
            colors = [CRIMSON_HI, (255, 196, 61), (112, 193, 255), LAVENDER, (255, 143, 171), ONLINE]
            for i, col in enumerate(colors):
                cx_i = rx0 + 48 + i * 72
                cy_i = ry0 + bar_h // 2
                sc_i = 1.28 if (i == 0 and t > 8.05) else 1.0
                if i == 0:
                    if t > 8.05:
                        d.ellipse([cx_i - 28, cy_i - 28, cx_i + 28, cy_i + 28], fill=(61, 46, 98, int(255*a*clamp01(bar_p))))
                    draw_heart(d, cx_i, cy_i, 18 * sc_i, (col[0], col[1], col[2], int(255*a*clamp01(bar_p))))
                else:
                    d.ellipse([cx_i - 16, cy_i - 16, cx_i + 16, cy_i + 16], fill=(col[0], col[1], col[2], int(220*a*clamp01(bar_p))))
                    d.ellipse([cx_i - 6, cy_i - 6, cx_i + 6, cy_i + 6], fill=(SURF_LOW[0], SURF_LOW[1], SURF_LOW[2], int(220*a*clamp01(bar_p))))

        # Final grouped reaction pill below bubble
        if t >= 8.38:
            pp = ease_out_back(seg(t, 8.38, 8.70))
            pw, ph = int(112 * lerp(0.6, 1.0, pp)), 48
            px0, py0 = bx0 + 18, by0 + 196
            draw_rounded_card(d, px0, py0, px0 + pw, py0 + ph, 24, (61, 46, 98), (137, 88, 242), 2, a * clamp01(pp))
            draw_heart(d, px0 + 34, py0 + 25, 13, (CRIMSON_HI[0], CRIMSON_HI[1], CRIMSON_HI[2], int(255*a)))
            d.text((px0 + 62, py0 + 10), "2", font=F_CARD_M, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*a)))

        # Second bubble below to fill panel cleanly
        p2 = ease_out_cubic(seg(t, 8.9, 9.4))
        if p2 > 0:
            draw_rounded_card(d, lx + 48, ly + 445, lx + 470, ly + 520, 22, SURF_HI, None, 0, a * p2)
            d.text((lx + 78, ly + 467), "Installed in 2 seconds!", font=F_MSG, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*a*p2)))

        # Right panel: Rich Link Preview card with crisp banner image
        rx, ry, rw, rh = 960, 250, 800, 620
        draw_rounded_card(d, rx, ry, rx + rw, ry + rh, 30, SURF_LOW, OUTLINE, 2, a)
        d.text((rx + 38, ry + 28), "Link Previews", font=F_CARD_M, fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(255*a)))

        lp = ease_out_quint(seg(t, 7.6, 8.3))
        cx0, cy0 = rx + 50, ry + 95 + lerp(40, 0, lp)
        cw, ch = rw - 100, 460
        draw_rounded_card(d, cx0, cy0, cx0 + cw, cy0 + ch, 22, (24, 21, 31), (50, 44, 64), 2, a * lp)
        # Simulated OG banner artwork inside card
        img_x0, img_y0, img_x1, img_y1 = cx0 + 18, cy0 + 18, cx0 + cw - 18, cy0 + 275
        d.rounded_rectangle([img_x0, img_y0, img_x1, img_y1], radius=14, fill=(38, 22, 34, int(255*a*lp)))
        # Subtle signal lines + mini icon inside banner
        for k in range(3):
            rad = 70 + k * 55 + ((t * 45) % 40)
            draw_ring(d, (img_x0 + img_x1)//2, (img_y0 + img_y1)//2, rad, 2, CRIMSON_HI, (0.35 - k * 0.08) * a * lp)
        mi = ICON_140.resize((104, 104), Image.LANCZOS)
        layer.alpha_composite(mi, (int((img_x0 + img_x1)//2 - 52), int((img_y0 + img_y1)//2 - 52)))
        d.text((cx0 + 28, cy0 + 298), "github.com", font=F_SMALL, fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(255*a*lp)))
        d.text((cx0 + 28, cy0 + 332), "Faint6005 / bloodlan", font=F_CARD_T, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*a*lp)))
        d.text((cx0 + 28, cy0 + 382), "Pure Blood Wi-Fi messenger, file sharing,", font=F_CARD_M, fill=(TEXT_MID[0], TEXT_MID[1], TEXT_MID[2], int(255*a*lp)))
        d.text((cx0 + 28, cy0 + 414), "and voice calls for Linux & Android.", font=F_CARD_M, fill=(TEXT_MID[0], TEXT_MID[1], TEXT_MID[2], int(255*a*lp)))

    # ---------------------------------------------------------
    # SCENE 4: 11.35 - 16.2 s | Files + Live Voice Calls
    # ---------------------------------------------------------
    if 11.30 <= t < 16.4:
        ein = ease_out_cubic(seg(t, 11.35, 11.75))
        eout = 1.0 - ease_in_out(seg(t, 15.9, 16.35))
        a = ein * eout
        draw_centered_text(layer, "Share files. Call live.", 102, F_TITLE, TEXT_HI, a, lerp(20, 0, ein))

        # File badges arriving on the left
        files = [
            ("APK", APK_GREEN, "bloodlan-v0.5.0.apk", "3.5 MB · Saved automatically", 11.65),
            ("PDF", PDF_RED, "architecture-notes.pdf", "1.4 MB · Downloads/bloodlan/", 12.15),
            ("ZIP", ZIP_AMBER, "weekend-photos.zip", "48.2 MB · Direct LAN TCP", 12.65),
        ]
        fx = 160
        for idx_f, (ext, col, fname, fsub, t0) in enumerate(files):
            fp = ease_out_quint(seg(t, t0, t0 + 0.5))
            if fp <= 0: continue
            fy = 275 + idx_f * 168 + lerp(40, 0, fp)
            draw_rounded_card(d, fx, fy, fx + 760, fy + 136, 26, SURF_LOW, OUTLINE, 2, a * fp)
            draw_rounded_card(d, fx + 28, fy + 28, fx + 128, fy + 108, 18, col, None, 0, a * fp)
            bb = d.textbbox((0, 0), ext, font=F_BADGE)
            d.text((fx + 78 - (bb[2]-bb[0])/2, fy + 53), ext, font=F_BADGE, fill=(255, 255, 255, int(255*a*fp)))
            d.text((fx + 158, fy + 33), fname, font=F_CARD_T, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*a*fp)))
            d.text((fx + 158, fy + 78), fsub, font=F_CARD_M, fill=(TEXT_MID[0], TEXT_MID[1], TEXT_MID[2], int(255*a*fp)))

        # Voice call card on the right with live waveform
        vx, vy, vw, vh = 1000, 275, 760, 472
        vp = ease_out_quint(seg(t, 12.1, 12.6))
        draw_rounded_card(d, vx, vy, vx + vw, vy + vh, 32, (46, 28, 82), (98, 66, 166), 2, a * vp)
        # Active call badge
        draw_rounded_card(d, vx + 36, vy + 36, vx + 240, vy + 82, 23, (29, 107, 71), None, 0, a * vp)
        d.text((vx + 62, vy + 46), "ON CALL · LAN", font=F_SMALL, fill=(232, 255, 243, int(255*a*vp)))
        d.text((vx + 36, vy + 114), "Phone  <->  Laptop", font=F_CARD_T, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*a*vp)))
        d.text((vx + 36, vy + 160), "16 kHz UDP voice · Speaker toggle · Never saved", font=F_CARD_M, fill=(LAVENDER[0], LAVENDER[1], LAVENDER[2], int(255*a*vp)))

        # Animated waveform bars locked to time
        n_bars = 28
        bw = 14
        gap = 8
        bx_start = vx + (vw - (n_bars * (bw + gap) - gap)) // 2
        by_mid = vy + 320
        for b_i in range(n_bars):
            env = math.sin(math.pi * b_i / (n_bars - 1))
            amp = (0.28 + 0.72 * abs(math.sin(t * 7.2 + b_i * 0.45) * math.cos(t * 3.1 - b_i * 0.2))) * env
            bh = max(14, int(130 * amp))
            bx = bx_start + b_i * (bw + gap)
            col = CRIMSON_HI if (b_i % 5 == 0) else LAVENDER
            d.rounded_rectangle([bx, by_mid - bh//2, bx + bw, by_mid + bh//2], radius=7, fill=(col[0], col[1], col[2], int(235*a*vp)))

    # ---------------------------------------------------------
    # SCENE 5: 16.1 - 20.0 s | Lightweight Blood Core Specs
    # ---------------------------------------------------------
    if 16.05 <= t < 20.15:
        ein = ease_out_cubic(seg(t, 16.10, 16.50))
        eout = 1.0 - ease_in_out(seg(t, 19.65, 20.10))
        a = ein * eout
        draw_centered_text(layer, "Tiny. Native. Local.", 140, F_TITLE, TEXT_HI, a, lerp(20, 0, ein))

        stats = [
            ("1.2 MB", "Background RAM", "Lightweight daemon on Linux", LAVENDER, 16.35),
            ("Pure Blood", "Native core", "Linux GTK3 & Android arm64", CRIMSON_HI, 16.65),
            ("Zero cloud", "No accounts", "Direct local Wi-Fi only", SEEN_CYAN, 16.95),
        ]
        cw, ch = 480, 340
        gap = 50
        start_x = (W - (3 * cw + 2 * gap)) // 2
        for i, (big, mid, sub, col, t0) in enumerate(stats):
            sp = ease_out_back(seg(t, t0, t0 + 0.48))
            sx = start_x + i * (cw + gap)
            sy = 330 + lerp(36, 0, ease_out_cubic(seg(t, t0, t0 + 0.45)))
            draw_rounded_card(d, sx, sy, sx + cw, sy + ch, 30, SURF_LOW, OUTLINE, 2, a * clamp01(sp))
            # Accent bar at top
            d.rounded_rectangle([sx + 36, sy + 36, sx + 120, sy + 44], radius=4, fill=(col[0], col[1], col[2], int(255*a)))
            d.text((sx + 36, sy + 88), big, font=F_BIG_STAT, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*a)))
            d.text((sx + 36, sy + 195), mid, font=F_CARD_T, fill=(col[0], col[1], col[2], int(255*a)))
            d.text((sx + 36, sy + 245), sub, font=F_CARD_M, fill=(TEXT_MID[0], TEXT_MID[1], TEXT_MID[2], int(255*a)))

        draw_centered_text(layer, "Plain unencrypted LAN — use on trusted Wi-Fi networks.", 770, F_SUB, TEXT_MID, a * 0.85)

    # ---------------------------------------------------------
    # SCENE 6: 19.9 - 24.0 s | Brand Lockup + Clean 1.8s Hold
    # ---------------------------------------------------------
    if t >= 19.85:
        ein = ease_out_quint(seg(t, 19.90, 20.65))
        # Subtle radial ring on reveal
        rp = seg(t, 19.95, 21.15)
        if rp < 1.0:
            draw_ring(d, W/2, 470, lerp(80, 560, ease_out_cubic(rp)), 4, CRIMSON_HI, (1 - rp) * 0.5)

        ic = ICON_190.copy()
        if ein < 0.99:
            arr = np.array(ic)
            arr[:,:,3] = (arr[:,:,3] * ein).astype(np.uint8)
            ic = Image.fromarray(arr, "RGBA")
        # Side-by-side optical lockup centered
        bb = d.textbbox((0, 0), "Bloodlan", font=F_BRAND)
        tw = bb[2] - bb[0]
        total_w = 190 + 38 + tw
        lx = int((W - total_w) / 2)
        ly = 370 + int(lerp(24, 0, ein))
        layer.alpha_composite(ic, (lx, ly))
        d.text((lx + 228, ly + 22), "Bloodlan", font=F_BRAND, fill=(TEXT_HI[0], TEXT_HI[1], TEXT_HI[2], int(255*ein)))

        sa = ease_out_cubic(seg(t, 20.55, 21.10))
        draw_centered_text(layer, "Linux & Android  ·  Apache-2.0", 635, F_BRAND_SUB, LAVENDER, sa)
        draw_centered_text(layer, "github.com/Faint6005/bloodlan", 695, F_CARD_M, TEXT_MID, sa * 0.9)

    img = Image.alpha_composite(img, layer).convert("RGB")
    return img.tobytes()

def generate_audio(wav_path):
    sr = 48000
    n = int(sr * DUR)
    t = np.arange(n, dtype=np.float64) / sr
    L = np.zeros(n, dtype=np.float64)
    R = np.zeros(n, dtype=np.float64)

    def add_tone(start, dur, freq, amp=0.15, decay=4.0, pan=0.0, harm=0.2):
        i0 = int(start * sr)
        i1 = min(n, int((start + dur) * sr))
        if i0 >= n or i1 <= i0: return
        tt = t[i0:i1] - start
        env = (1.0 - np.exp(-tt * 80.0)) * np.exp(-tt * decay)
        sig = (np.sin(2*math.pi*freq*tt) + harm * np.sin(4*math.pi*freq*tt)) * env * amp
        lg = math.cos((pan + 1.0) * math.pi / 4.0)
        rg = math.sin((pan + 1.0) * math.pi / 4.0)
        L[i0:i1] += sig * lg
        R[i0:i1] += sig * rg

    def add_kick(start, amp=0.32):
        i0 = int(start * sr)
        i1 = min(n, int((start + 0.28) * sr))
        if i0 >= n or i1 <= i0: return
        tt = t[i0:i1] - start
        freq = 125.0 * np.exp(-tt * 14.0) + 42.0
        phase = 2*math.pi * np.cumsum(freq) / sr
        env = np.exp(-tt * 11.0)
        sig = np.sin(phase) * env * amp
        L[i0:i1] += sig * 0.707
        R[i0:i1] += sig * 0.707

    def add_hat(start, amp=0.045):
        i0 = int(start * sr)
        i1 = min(n, int((start + 0.05) * sr))
        if i0 >= n or i1 <= i0: return
        tt = t[i0:i1] - start
        rng = np.random.default_rng(int(start * 1000) + 7)
        noise = rng.normal(0, 1, i1 - i0)
        env = np.exp(-tt * 65.0)
        sig = noise * env * amp
        L[i0:i1] += sig * 0.65
        R[i0:i1] += sig * 0.75

    # Clean dark-electronic 120 BPM groove (beats every 0.5 s)
    for b in np.arange(0.32, 20.0, 0.5):
        add_kick(float(b), 0.26 if b > 2.4 else 0.18)
        if b > 2.4:
            add_hat(float(b) + 0.25, 0.032)

    # Warm ambient minor pad chord progression
    chords = [
        (0.0, 4.0, [110.0, 164.81, 220.0, 261.63]),
        (4.0, 4.0, [98.0, 146.83, 196.0, 246.94]),
        (8.0, 4.0, [87.31, 130.81, 174.61, 220.0]),
        (12.0, 4.0, [110.0, 164.81, 220.0, 261.63]),
        (16.0, 4.0, [98.0, 146.83, 196.0, 246.94]),
        (19.9, 4.1, [110.0, 164.81, 220.0, 329.63]),
    ]
    for s, d_c, freqs in chords:
        for fi, f in enumerate(freqs):
            add_tone(s, d_c + 0.4, f, amp=0.052, decay=0.85 if s < 19.0 else 0.65, pan=-0.35 + fi * 0.23, harm=0.12)

    # Beat-locked UI foley cues
    add_tone(0.32, 0.55, 196.0, amp=0.20, decay=4.5, harm=0.35)      # Drop land
    add_tone(1.25, 0.35, 329.63, amp=0.14, decay=6.0, harm=0.25)     # "Still connected."
    add_tone(3.15, 0.22, 440.0, amp=0.11, decay=9.0, pan=-0.3)       # Devices link
    add_tone(3.90, 0.14, 523.25, amp=0.08, decay=12.0, pan=-0.2)     # Msg 1
    add_tone(4.60, 0.14, 587.33, amp=0.09, decay=12.0, pan=0.25)     # Msg 2
    add_tone(5.55, 0.26, 783.99, amp=0.13, decay=8.0, pan=0.3)       # Seen tick chime
    add_tone(8.18, 0.22, 659.25, amp=0.14, decay=9.0, pan=-0.25)     # Heart react pop
    add_tone(8.22, 0.28, 987.77, amp=0.10, decay=8.0, pan=-0.2)
    add_tone(11.65, 0.18, 392.0, amp=0.09, decay=10.0, pan=-0.3)     # APK badge
    add_tone(12.15, 0.18, 440.0, amp=0.09, decay=10.0, pan=-0.2)     # PDF badge
    add_tone(12.65, 0.18, 523.25, amp=0.09, decay=10.0, pan=-0.1)    # ZIP badge
    add_tone(19.90, 1.4, 440.0, amp=0.14, decay=2.0, pan=0.0, harm=0.3)  # Final brand hit

    # Soft limiter + master fade out tail
    peak = max(1e-6, float(np.max(np.abs(np.concatenate([L, R])))))
    gain = min(0.85 / peak, 1.6)
    L *= gain
    R *= gain
    fade_n = int(sr * 1.2)
    env_end = np.linspace(1.0, 0.0, fade_n)
    L[-fade_n:] *= env_end
    R[-fade_n:] *= env_end

    interleaved = np.empty(n * 2, dtype=np.int16)
    interleaved[0::2] = np.clip(L * 32767.0, -32767, 32767).astype(np.int16)
    interleaved[1::2] = np.clip(R * 32767.0, -32767, 32767).astype(np.int16)
    with wave.open(wav_path, "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        wf.writeframes(interleaved.tobytes())

def main():
    wav_path = os.path.join(OUT_DIR, "audio.wav")
    mp4_path = os.path.join(OUT_DIR, "bloodlan-promo.mp4")
    sheet_path = os.path.join(OUT_DIR, "contact_sheet.png")
    print("Generating audio...")
    generate_audio(wav_path)

    print(f"Rendering {N_FRAMES} frames at {W}x{H} @ {FPS}fps...")
    ff = subprocess.Popen([
        "ffmpeg", "-y", "-loglevel", "error",
        "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
        "-i", wav_path,
        "-af", "loudnorm=I=-15:TP=-1.5:LRA=11",
        "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p",
        "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709",
        "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
        "-movflags", "+faststart",
        mp4_path,
    ], stdin=subprocess.PIPE)

    sample_indices = {int(s * FPS) for s in (0.4, 1.5, 3.2, 4.8, 5.7, 7.95, 8.75, 10.0, 12.8, 14.2, 17.5, 22.0)}
    thumbs = []
    with ProcessPoolExecutor(max_workers=os.cpu_count() or 2) as ex:
        batch = 48
        for start in range(0, N_FRAMES, batch):
            idxs = list(range(start, min(N_FRAMES, start + batch)))
            for i, raw in zip(idxs, ex.map(render_frame, idxs)):
                ff.stdin.write(raw)
                if i in sample_indices:
                    im = Image.frombytes("RGB", (W, H), raw).resize((480, 270), Image.LANCZOS)
                    thumbs.append((i / FPS, im))
            if (start // batch) % 5 == 0:
                print(f"  progress: {min(N_FRAMES, start + batch)}/{N_FRAMES}")

    ff.stdin.close()
    rc = ff.wait()
    if rc != 0:
        sys.exit(rc)

    # 4x3 contact sheet for fast visual review
    sheet = Image.new("RGB", (480 * 4, 270 * 3), (12, 10, 14))
    sd = ImageDraw.Draw(sheet)
    for k, (ts, im) in enumerate(sorted(thumbs, key=lambda x: x[0])[:12]):
        x = (k % 4) * 480
        y = (k // 4) * 270
        sheet.paste(im, (x, y))
        sd.rectangle([x + 6, y + 6, x + 82, y + 30], fill=(0, 0, 0))
        sd.text((x + 12, y + 9), f"{ts:.1f}s", fill=(255, 255, 255))
    sheet.save(sheet_path)
    # Save crisp 1280px poster frame from final lockup (22.0 s)
    poster = Image.frombytes("RGB", (W, H), render_frame(int(22.0 * FPS))).resize((1280, 720), Image.LANCZOS)
    poster.save(os.path.join(OUT_DIR, "bloodlan-poster.jpg"), quality=90)
    print("Done:", mp4_path, os.path.getsize(mp4_path), "bytes")

if __name__ == "__main__":
    main()
