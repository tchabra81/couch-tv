"""Wordmark-style icon options (condensed, Netflix-like lettering) for Fire TV's grey cards."""
import sys
import cairocffi as cairo
from make_icon2 import couch, rrect, extents, WHITE

RED = (0xD9 / 255, 0x2B / 255, 0x3A / 255)
LIFT = (0.36, 0.37, 0.39)  # the card's highlighted grey


def wordmark(cr, s, cy, width, color):
    cr.select_font_face("Anton", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_NORMAL)
    cr.set_font_size(100)
    e = extents(cr, "COUCH TV")
    size = 100 * width / e.width
    cr.set_font_size(size)
    e = extents(cr, "COUCH TV")
    cr.set_source_rgb(*color)
    cr.move_to((s - e.width) / 2 - e.x_bearing, cy - (e.y_bearing + e.height / 2))
    cr.show_text("COUCH TV")


def draw(option, s):
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, s, s)
    cr = cairo.Context(surf)
    if option == 3:
        cr.set_source_rgb(*LIFT)
        cr.paint()
    if option == 1:
        k = 0.52 / 0.66
        cr.save()
        cr.translate(s * 0.5 * (1 - k), s * 0.15 - k * s * 0.27)
        cr.scale(k, k)
        couch(cr, s, WHITE, RED)
        cr.restore()
        wordmark(cr, s, s * 0.73, s * 0.78, RED)
    else:
        wordmark(cr, s, s * 0.5, s * 0.92, RED)
    return surf


def tile_row(path, options):
    tw, th, gap = 360, 203, 28
    W = 50 * 2 + tw * 2 + gap
    rowh = th + 70
    H = 40 + rowh * len(options) + 10
    surf = cairo.ImageSurface(cairo.FORMAT_RGB24, W, H)
    cr = cairo.Context(surf)
    cr.set_source_rgb(0.08, 0.085, 0.09)
    cr.paint()
    for r, opt in enumerate(options):
        for i, (grey, label) in enumerate([((0.29, 0.31, 0.34), "normal"), (LIFT, "highlighted")]):
            x, y = 50 + i * (tw + gap), 40 + r * rowh
            if i == 1:
                cr.set_source_rgb(0.85, 0.86, 0.88)
                cr.rectangle(x - 5, y - 5, tw + 10, th + 10)
                cr.fill()
            cr.set_source_rgb(*grey)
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
            cr.set_source_rgb(0.8, 0.82, 0.85)
            cr.select_font_face("Inter", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
            cr.set_font_size(22)
            t = f"Option {opt} · {label}"
            e = extents(cr, t)
            cr.move_to(x + (tw - e.width) / 2, y + th + 40)
            cr.show_text(t)
    surf.write_to_png(path)


if __name__ == "__main__":
    tile_row(sys.argv[1], [1, 2, 3])


def export(option, res):
    import os
    for folder, size in [("mipmap-mdpi", 96), ("mipmap-hdpi", 144), ("mipmap-xhdpi", 192), ("mipmap-xxhdpi", 288), ("mipmap-xxxhdpi", 384)]:
        draw(option, size).write_to_png(os.path.join(res, folder, "ic_launcher.png"))
    # Android TV's wide banner: white sofa and lettering on red.
    W, H = 640, 360
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, W, H)
    cr = cairo.Context(surf)
    g = cairo.LinearGradient(0, 0, 0, H)
    g.add_color_stop_rgb(0, 0xC9 / 255, 0x30 / 255, 0x3D / 255)
    g.add_color_stop_rgb(1, 0xA8 / 255, 0x22 / 255, 0x30 / 255)
    cr.set_source(g)
    cr.paint()
    mark = H * 0.58
    cr.select_font_face("Anton", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_NORMAL)
    cr.set_font_size(H * 0.26)
    e = extents(cr, "COUCH TV")
    gap = W * 0.03
    left = (W - (mark + gap + e.width)) / 2
    cr.save()
    cr.translate(left, (H - mark) / 2)
    cr.scale(mark / 1024, mark / 1024)
    couch(cr, 1024, WHITE, (0xC9 / 255, 0x30 / 255, 0x3D / 255))
    cr.restore()
    cr.set_source_rgb(*WHITE)
    cr.move_to(left + mark + gap - e.x_bearing, H / 2 - (e.y_bearing + e.height / 2))
    cr.show_text("COUCH TV")
    small = cairo.ImageSurface(cairo.FORMAT_ARGB32, 320, 180)
    c2 = cairo.Context(small)
    c2.scale(0.5, 0.5)
    c2.set_source_surface(surf, 0, 0)
    c2.paint()
    small.write_to_png(os.path.join(res, "drawable-xhdpi", "banner.png"))
    draw(option, 512).write_to_png("/home/claude/couch-tv/art/icon-512.png")
