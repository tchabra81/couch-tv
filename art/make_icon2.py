"""Clean launcher-icon options for Couch TV, drawn with cairo, plus a Fire TV row preview."""
import math
import os
import sys
import cairocffi as cairo
from collections import namedtuple

Ext = namedtuple('Ext', 'x_bearing y_bearing width height x_advance y_advance')


def extents(cr, text):
    return Ext(*cr.text_extents(text))

RED = (0xC9 / 255, 0x30 / 255, 0x3D / 255)
RED_DEEP = (0xA8 / 255, 0x22 / 255, 0x30 / 255)
INK = (0x07 / 255, 0x08 / 255, 0x0B / 255)
CHAR = (0x14 / 255, 0x16 / 255, 0x1C / 255)
WHITE = (1, 1, 1)


def rrect(cr, x, y, w, h, r):
    r = min(r, w / 2, h / 2)
    cr.new_sub_path()
    cr.arc(x + w - r, y + r, r, -math.pi / 2, 0)
    cr.arc(x + w - r, y + h - r, r, 0, math.pi / 2)
    cr.arc(x + r, y + h - r, r, math.pi / 2, math.pi)
    cr.arc(x + r, y + r, r, math.pi, 3 * math.pi / 2)
    cr.close_path()


def background(cr, s, top, bottom, radius=0.22):
    rrect(cr, 0, 0, s, s, s * radius)
    g = cairo.LinearGradient(0, 0, 0, s)
    g.add_color_stop_rgb(0, *top)
    g.add_color_stop_rgb(1, *bottom)
    cr.set_source(g)
    cr.fill()


def couch(cr, s, color, cut):
    """A sofa: backrest with a play triangle cut out, two arms, a seat and short legs."""
    cx = s / 2
    w = s * 0.66
    x0 = cx - w / 2
    # backrest
    bw, bh = w * 0.80, s * 0.27
    bx, by = cx - bw / 2, s * 0.27
    cr.set_source_rgb(*color)
    rrect(cr, bx, by, bw, bh, s * 0.06)
    cr.fill()
    # play triangle cut into the backrest
    t = bh * 0.52
    tcx, tcy = cx + t * 0.08, by + bh * 0.47
    cr.set_source_rgb(*cut)
    cr.move_to(tcx - t * 0.42, tcy - t * 0.5)
    cr.line_to(tcx - t * 0.42, tcy + t * 0.5)
    cr.line_to(tcx + t * 0.5, tcy)
    cr.close_path()
    cr.fill()
    # arms
    aw, ah = w * 0.17, s * 0.27
    ay = s * 0.44
    cr.set_source_rgb(*color)
    rrect(cr, x0, ay, aw, ah, aw * 0.45)
    cr.fill()
    rrect(cr, x0 + w - aw, ay, aw, ah, aw * 0.45)
    cr.fill()
    # seat (gap between seat and backrest reads as a cushion line)
    sx, sy = x0 + aw * 0.72, s * 0.565
    sw, sh = w - aw * 1.44, s * 0.145
    rrect(cr, sx, sy, sw, sh, s * 0.035)
    cr.fill()
    # legs
    lw, lh = s * 0.045, s * 0.06
    for lx in (x0 + aw * 0.35, x0 + w - aw * 0.35 - lw):
        rrect(cr, lx, ay + ah - s * 0.005, lw, lh, lw * 0.35)
        cr.fill()


def tv(cr, s, outline, play):
    """A rounded screen with a play triangle and a short stand."""
    w, h = s * 0.62, s * 0.42
    x, y = (s - w) / 2, s * 0.24
    lw = s * 0.06
    cr.set_source_rgb(*outline)
    rrect(cr, x, y, w, h, s * 0.08)
    cr.set_line_width(lw)
    cr.stroke()
    t = h * 0.42
    cx, cy = s / 2 + t * 0.08, y + h / 2
    cr.set_source_rgb(*play)
    cr.move_to(cx - t * 0.42, cy - t * 0.5)
    cr.line_to(cx - t * 0.42, cy + t * 0.5)
    cr.line_to(cx + t * 0.5, cy)
    cr.close_path()
    cr.fill()
    cr.set_source_rgb(*outline)
    rrect(cr, s * 0.36, y + h + s * 0.07, s * 0.28, s * 0.055, s * 0.027)
    cr.fill()


def wordmark(cr, s):
    cr.select_font_face("Inter", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
    cr.set_font_size(s * 0.25)
    text = "couch"
    ext = extents(cr, text)
    x = (s - ext.width) / 2 - ext.x_bearing
    y = s * 0.50
    cr.set_source_rgb(*WHITE)
    cr.move_to(x, y)
    cr.show_text(text)
    # red "TV" pill under it
    pw, ph = s * 0.34, s * 0.17
    px, py = (s - pw) / 2, s * 0.58
    cr.set_source_rgb(*RED)
    rrect(cr, px, py, pw, ph, ph / 2)
    cr.fill()
    cr.set_font_size(s * 0.12)
    e2 = extents(cr, "TV")
    cr.set_source_rgb(*WHITE)
    cr.move_to((s - e2.width) / 2 - e2.x_bearing, py + ph / 2 - (e2.y_bearing + e2.height / 2))
    cr.show_text("TV")


def draw(option, s):
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, s, s)
    cr = cairo.Context(surf)
    if option == 5:
        # No background at all: Fire TV's own grey card shows through, so the
        # icon blends into the tile whether or not it's highlighted.
        k = 0.56 / 0.66
        cr.save()
        cr.translate(s * 0.5 * (1 - k), s * 0.14 - k * s * 0.27)
        cr.scale(k, k)
        couch(cr, s, WHITE, RED)
        cr.restore()
        cr.select_font_face("Inter", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
        cr.set_font_size(s * 0.165)
        e = extents(cr, "Couch TV")
        cr.set_source_rgb(*WHITE)
        cr.move_to((s - e.width) / 2 - e.x_bearing, s * 0.745 - (e.y_bearing + e.height / 2))
        cr.show_text("Couch TV")
        return surf
    if option == 1:
        background(cr, s, RED, RED_DEEP)
        couch(cr, s, WHITE, RED)
    elif option == 2:
        background(cr, s, CHAR, INK)
        couch(cr, s, WHITE, INK)
    elif option == 3:
        background(cr, s, CHAR, INK)
        tv(cr, s, WHITE, RED)
    else:
        background(cr, s, CHAR, INK)
        wordmark(cr, s)
    return surf


def preview(path, options):
    """Fire TV's Recently used row: square icons sit on grey cards."""
    tw, th, gap = 400, 225, 28
    W = 60 * 2 + len(options) * tw + (len(options) - 1) * gap
    H = 340
    surf = cairo.ImageSurface(cairo.FORMAT_RGB24, W, H)
    cr = cairo.Context(surf)
    cr.set_source_rgb(0.11, 0.115, 0.12)
    cr.paint()
    for i, opt in enumerate(options):
        x = 60 + i * (tw + gap)
        y = 50
        cr.set_source_rgb(0.33, 0.34, 0.35)
        cr.rectangle(x, y, tw, th)
        cr.fill()
        icon = draw(opt, 1024)
        size = th * 0.92
        cr.save()
        cr.translate(x + (tw - size) / 2, y + (th - size) / 2)
        cr.scale(size / 1024, size / 1024)
        cr.set_source_surface(icon, 0, 0)
        cr.paint()
        cr.restore()
        cr.set_source_rgb(0.85, 0.87, 0.9)
        cr.select_font_face("Inter", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
        cr.set_font_size(30)
        label = f"Option {i + 1}"
        e = extents(cr, label)
        cr.move_to(x + (tw - e.width) / 2, y + th + 50)
        cr.show_text(label)
    surf.write_to_png(path)


def export(option, res):
    # Twice the usual sizes: Fire TV blows the icon up to fill a home-screen card.
    for folder, size in [("mipmap-mdpi", 96), ("mipmap-hdpi", 144), ("mipmap-xhdpi", 192), ("mipmap-xxhdpi", 288), ("mipmap-xxxhdpi", 384)]:
        os.makedirs(os.path.join(res, folder), exist_ok=True)
        draw(option, size).write_to_png(os.path.join(res, folder, "ic_launcher.png"))
    # Android TV / Google TV launchers use a 16:9 banner: the same mark beside the name.
    W, H = 320 * 2, 180 * 2
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, W, H)
    cr = cairo.Context(surf)
    g = cairo.LinearGradient(0, 0, 0, H)
    top, bottom = (RED, RED_DEEP) if option in (1, 5) else (CHAR, INK)
    g.add_color_stop_rgb(0, *top)
    g.add_color_stop_rgb(1, *bottom)
    cr.set_source(g)
    cr.paint()
    # The mark on its own (no rounded tile), then the name, centred as a pair.
    mark = H * 0.62
    cr.select_font_face("Inter", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
    cr.set_font_size(H * 0.19)
    e = extents(cr, "Couch TV")
    gap = W * 0.025
    total = mark + gap + e.width
    left = (W - total) / 2
    cr.save()
    cr.translate(left, (H - mark) / 2)
    cr.scale(mark / 1024, mark / 1024)
    if option in (1, 2, 5):
        couch(cr, 1024, WHITE, INK if option == 2 else RED)
    elif option == 3:
        tv(cr, 1024, WHITE, RED)
    cr.restore()
    cr.set_source_rgb(*WHITE)
    cr.move_to(left + mark + gap - e.x_bearing, H / 2 - (e.y_bearing + e.height / 2))
    cr.show_text("Couch TV")
    small = cairo.ImageSurface(cairo.FORMAT_ARGB32, 320, 180)
    c2 = cairo.Context(small)
    c2.scale(0.5, 0.5)
    c2.set_source_surface(surf, 0, 0)
    c2.get_source().set_filter(cairo.FILTER_BEST)
    c2.paint()
    small.write_to_png(os.path.join(res, "drawable-xhdpi", "banner.png"))
    draw(option, 512).write_to_png("/home/claude/couch-tv/art/icon-512.png")


def tile_preview(path, option):
    """The icon on Fire TV's grey card, normal and highlighted."""
    tw, th, gap = 420, 236, 40
    W, H = 60 * 2 + tw * 2 + gap, 360
    surf = cairo.ImageSurface(cairo.FORMAT_RGB24, W, H)
    cr = cairo.Context(surf)
    cr.set_source_rgb(0.08, 0.085, 0.09)
    cr.paint()
    for i, (grey, label) in enumerate([((0.29, 0.31, 0.34), "Normal"), ((0.36, 0.37, 0.39), "Highlighted")]):
        x, y = 60 + i * (tw + gap), 50
        if i == 1:
            cr.set_source_rgb(0.85, 0.86, 0.88)
            cr.rectangle(x - 6, y - 6, tw + 12, th + 12)
            cr.fill()
        cr.set_source_rgb(*grey)
        cr.rectangle(x, y, tw, th)
        cr.fill()
        icon = draw(option, 1024)
        size = th * 0.92
        cr.save()
        cr.translate(x + (tw - size) / 2, y + (th - size) / 2)
        cr.scale(size / 1024, size / 1024)
        cr.set_source_surface(icon, 0, 0)
        cr.paint()
        cr.restore()
        cr.set_source_rgb(0.8, 0.82, 0.85)
        cr.select_font_face("Inter", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_NORMAL)
        cr.set_font_size(26)
        e = extents(cr, label)
        cr.move_to(x + (tw - e.width) / 2, y + th + 52)
        cr.show_text(label)
    surf.write_to_png(path)


if __name__ == "__main__":
    if sys.argv[1] == "preview":
        preview(sys.argv[2], [1, 2, 3, 4])
    elif sys.argv[1] == "tile":
        tile_preview(sys.argv[2], int(sys.argv[3]))
    else:
        export(int(sys.argv[2]), sys.argv[3])
