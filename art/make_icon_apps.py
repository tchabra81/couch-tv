"""App icons for the iPhone and Windows versions: the sofa and red lettering on a dark tile."""
import sys
import cairocffi as cairo
from make_icon2 import couch, WHITE
from make_icon3 import wordmark, RED

BG_TOP = (0x1C / 255, 0x1E / 255, 0x24 / 255)
BG_BOT = (0x0B / 255, 0x0C / 255, 0x10 / 255)


def draw(s, with_word=True, rounded=False):
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, s, s)
    cr = cairo.Context(surf)
    if rounded:
        from make_icon2 import rrect
        rrect(cr, 0, 0, s, s, s * 0.2)
        cr.clip()
    g = cairo.LinearGradient(0, 0, 0, s)
    g.add_color_stop_rgb(0, *BG_TOP)
    g.add_color_stop_rgb(1, *BG_BOT)
    cr.set_source(g)
    cr.paint()
    if with_word:
        k = 0.56 / 0.66
        cr.save()
        cr.translate(s * 0.5 * (1 - k), s * 0.13 - k * s * 0.27)
        cr.scale(k, k)
        couch(cr, s, WHITE, RED)
        cr.restore()
        wordmark(cr, s, s * 0.74, s * 0.74, RED)
    else:
        k = 1.12
        cr.save()
        cr.translate(s * 0.5 * (1 - k), s * 0.5 * (1 - k) + s * 0.02)
        cr.scale(k, k)
        couch(cr, s, WHITE, RED)
        cr.restore()
    return surf


if __name__ == "__main__":
    out = sys.argv[1]
    draw(1024).write_to_png(f"{out}/icon-ios-1024.png")
    draw(512, with_word=True, rounded=True).write_to_png(f"{out}/icon-desktop-512.png")
    draw(256, with_word=False, rounded=True).write_to_png(f"{out}/icon-desktop-256-plain.png")
    print("ok")
