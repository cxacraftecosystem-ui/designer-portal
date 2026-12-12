import argparse
import hashlib
import json
import math
import pathlib
import struct
import sys
import zlib

HERE = pathlib.Path(__file__).resolve().parent
INPUTS = HERE / "inputs"
FIXTURES = HERE / "fixtures.json"
BENCH_SET = HERE.parent / "bench" / "set.json"
IMAGE_MAGIC = b"TRC1"
TRUTH_MAGIC = b"TRM1"


class Rng:
    def __init__(self, seed):
        self.state = (seed * 0x9E3779B97F4A7C15 + 1) & 0xFFFFFFFFFFFFFFFF
        self.spare = None

    def next_u64(self):
        self.state = (self.state + 0x9E3779B97F4A7C15) & 0xFFFFFFFFFFFFFFFF
        z = self.state
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & 0xFFFFFFFFFFFFFFFF
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & 0xFFFFFFFFFFFFFFFF
        return z ^ (z >> 31)

    def uniform(self):
        return (self.next_u64() >> 11) / float(1 << 53)

    def gauss(self):
        if self.spare is not None:
            value, self.spare = self.spare, None
            return value
        u1 = max(self.uniform(), 1e-12)
        u2 = self.uniform()
        radius = math.sqrt(-2.0 * math.log(u1))
        self.spare = radius * math.sin(2.0 * math.pi * u2)
        return radius * math.cos(2.0 * math.pi * u2)


class Canvas:
    def __init__(self, width, height, colour):
        self.width = width
        self.height = height
        n = width * height
        self.r = [float(colour[0])] * n
        self.g = [float(colour[1])] * n
        self.b = [float(colour[2])] * n
        self.ink = bytearray(n)
        self.labels = bytearray(n)

    def blend(self, i, colour, cover):
        if cover <= 0.0:
            return
        if cover > 1.0:
            cover = 1.0
        keep = 1.0 - cover
        self.r[i] = self.r[i] * keep + colour[0] * cover
        self.g[i] = self.g[i] * keep + colour[1] * cover
        self.b[i] = self.b[i] * keep + colour[2] * cover

    def segment(self, x0, y0, x1, y1, width, colour, truth=True):
        half = width / 2.0
        pad = half + 1.5
        xa = max(0, int(math.floor(min(x0, x1) - pad)))
        xb = min(self.width - 1, int(math.ceil(max(x0, x1) + pad)))
        ya = max(0, int(math.floor(min(y0, y1) - pad)))
        yb = min(self.height - 1, int(math.ceil(max(y0, y1) + pad)))
        dx = x1 - x0
        dy = y1 - y0
        length2 = dx * dx + dy * dy
        for y in range(ya, yb + 1):
            py = y + 0.5
            row = y * self.width
            for x in range(xa, xb + 1):
                px = x + 0.5
                if length2 == 0.0:
                    t = 0.0
                else:
                    t = ((px - x0) * dx + (py - y0) * dy) / length2
                    t = 0.0 if t < 0.0 else 1.0 if t > 1.0 else t
                ex = px - (x0 + t * dx)
                ey = py - (y0 + t * dy)
                d = math.sqrt(ex * ex + ey * ey)
                cover = half + 0.5 - d
                if cover > 0.0:
                    self.blend(row + x, colour, cover)
                    if truth and cover >= 0.5:
                        self.ink[row + x] = 1

    def polyline(self, points, width, colour, closed=False, truth=True):
        count = len(points)
        last = count if closed else count - 1
        for k in range(last):
            a = points[k]
            b = points[(k + 1) % count]
            self.segment(a[0], a[1], b[0], b[1], width, colour, truth)

    def ellipse_outline(self, cx, cy, rx, ry, width, colour, steps=72):
        points = [
            (cx + rx * math.cos(2.0 * math.pi * k / steps), cy + ry * math.sin(2.0 * math.pi * k / steps))
            for k in range(steps)
        ]
        self.polyline(points, width, colour, closed=True)

    def fill(self, inside, box, colour, truth=True, label=0):
        xa, ya, xb, yb = box
        xa = max(0, xa)
        ya = max(0, ya)
        xb = min(self.width - 1, xb)
        yb = min(self.height - 1, yb)
        sub = ((0.25, 0.25), (0.75, 0.25), (0.25, 0.75), (0.75, 0.75))
        covered = {}
        for y in range(ya, yb + 1):
            for x in range(xa, xb + 1):
                hits = 0
                for ox, oy in sub:
                    if inside(x + ox, y + oy):
                        hits += 1
                if hits:
                    self.blend(y * self.width + x, colour, hits / 4.0)
                    if hits >= 2:
                        covered[(x, y)] = True
                        if label:
                            self.labels[y * self.width + x] = label
        if truth:
            for (x, y) in covered:
                if (
                    (x - 1, y) not in covered
                    or (x + 1, y) not in covered
                    or (x, y - 1) not in covered
                    or (x, y + 1) not in covered
                ):
                    self.ink[y * self.width + x] = 1

    def disc(self, cx, cy, radius, colour, truth=True, label=0):
        box = (int(cx - radius - 1), int(cy - radius - 1), int(cx + radius + 1), int(cy + radius + 1))
        self.fill(lambda x, y: (x - cx) ** 2 + (y - cy) ** 2 <= radius * radius, box, colour, truth, label)

    def polygon(self, points, colour, truth=True, label=0):
        xs = [p[0] for p in points]
        ys = [p[1] for p in points]
        box = (int(min(xs)) - 1, int(min(ys)) - 1, int(max(xs)) + 1, int(max(ys)) + 1)

        def inside(x, y):
            hit = False
            j = len(points) - 1
            for i in range(len(points)):
                xi, yi = points[i]
                xj, yj = points[j]
                if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
                    hit = not hit
                j = i
            return hit

        self.fill(inside, box, colour, truth, label)

    def each(self, fn):
        for y in range(self.height):
            row = y * self.width
            for x in range(self.width):
                i = row + x
                self.r[i], self.g[i], self.b[i] = fn(x, y, self.r[i], self.g[i], self.b[i])

    def rgba(self):
        out = bytearray(self.width * self.height * 4)
        for i in range(self.width * self.height):
            out[4 * i] = clamp_byte(self.r[i])
            out[4 * i + 1] = clamp_byte(self.g[i])
            out[4 * i + 2] = clamp_byte(self.b[i])
            out[4 * i + 3] = 255
        return bytes(out)


def clamp_byte(v):
    v = int(math.floor(v + 0.5))
    return 0 if v < 0 else 255 if v > 255 else v


INK = (28, 24, 22)
PAPER = (246, 243, 236)


def sketch(canvas, scale=1.0, ox=0.0, oy=0.0, width=2.6, colour=INK):
    def p(x, y):
        return (ox + x * scale, oy + y * scale)

    canvas.polyline([p(20, 150), p(60, 40), p(110, 120), p(160, 30), p(220, 140)], width * scale, colour)
    canvas.ellipse_outline(ox + 128 * scale, oy + 96 * scale, 46 * scale, 30 * scale, width * scale, colour)
    spiral = []
    for k in range(90):
        t = k / 89.0 * 4.0 * math.pi
        radius = 4.0 + 5.0 * t
        spiral.append(p(196 + radius * math.cos(t) * 0.55, 150 + radius * math.sin(t) * 0.45))
    canvas.polyline(spiral, width * 0.8 * scale, colour)
    canvas.polyline([p(30, 175), p(90, 182), p(150, 170), p(230, 180)], width * 1.6 * scale, colour)
    canvas.segment(*p(70, 60), *p(70, 160), width * scale, colour)


def add_gauss(canvas, rng, sigma):
    canvas.each(lambda x, y, r, g, b: (r + sigma * rng.gauss(), g + sigma * rng.gauss(), b + sigma * rng.gauss()))


def add_impulse(canvas, rng, fraction):
    def fn(x, y, r, g, b):
        u = rng.uniform()
        if u < fraction / 2.0:
            return (0.0, 0.0, 0.0)
        if u < fraction:
            return (255.0, 255.0, 255.0)
        return (r, g, b)

    canvas.each(fn)


def dct_matrix():
    m = []
    for k in range(8):
        alpha = math.sqrt(1.0 / 8.0) if k == 0 else math.sqrt(2.0 / 8.0)
        m.append([alpha * math.cos(math.pi * (2 * n + 1) * k / 16.0) for n in range(8)])
    return m


def jpeg_block(canvas, quality_step):
    m = dct_matrix()
    for channel in (canvas.r, canvas.g, canvas.b):
        for by in range(0, canvas.height - canvas.height % 8, 8):
            for bx in range(0, canvas.width - canvas.width % 8, 8):
                block = [[channel[(by + y) * canvas.width + bx + x] - 128.0 for x in range(8)] for y in range(8)]
                rows = [[sum(m[k][n] * block[y][n] for n in range(8)) for k in range(8)] for y in range(8)]
                coef = [[sum(m[k][n] * rows[n][u] for n in range(8)) for u in range(8)] for k in range(8)]
                for v in range(8):
                    for u in range(8):
                        step = quality_step * (1.0 + (u + v) * 0.75)
                        coef[v][u] = round(coef[v][u] / step) * step
                cols = [[sum(m[k][n] * coef[k][u] for k in range(8)) for u in range(8)] for n in range(8)]
                for y in range(8):
                    for x in range(8):
                        value = sum(m[k][x] * cols[y][k] for k in range(8)) + 128.0
                        channel[(by + y) * canvas.width + bx + x] = value


def line_drawing(seed, sigma=0.0):
    c = Canvas(256, 192, PAPER)
    sketch(c)
    if sigma > 0.0:
        add_gauss(c, Rng(seed), sigma)
    return c


def fixture_line_clean():
    return line_drawing(1)


def fixture_line_gauss(sigma):
    return lambda: line_drawing(10 + int(sigma), sigma)


def fixture_line_impulse():
    c = line_drawing(3)
    add_impulse(c, Rng(3), 0.03)
    return c


def fixture_thin_strokes():
    c = Canvas(200, 150, (250, 250, 250))
    grey = (110, 110, 110)
    for k in range(6):
        c.segment(12, 14 + k * 22, 188, 20 + k * 21, 1.0, grey)
    c.ellipse_outline(100, 75, 60, 40, 1.0, grey, steps=96)
    c.polyline([(20, 140), (60, 100), (100, 135), (140, 95), (180, 130)], 1.0, grey)
    return c


def motif(c, ox, oy, s):
    c.disc(ox + 60 * s, oy + 60 * s, 38 * s, (200, 40, 50), label=1)
    c.polygon([(ox + 110 * s, oy + 25 * s), (ox + 190 * s, oy + 25 * s), (ox + 190 * s, oy + 100 * s), (ox + 110 * s, oy + 100 * s)], (30, 70, 170), label=2)
    c.polygon([(ox + 40 * s, oy + 190 * s), (ox + 100 * s, oy + 115 * s), (ox + 160 * s, oy + 190 * s)], (235, 190, 30), label=3)
    c.disc(ox + 185 * s, oy + 160 * s, 22 * s, (20, 120, 60), label=4)


def fixture_colour_hole():
    c = Canvas(180, 140, (238, 228, 205))
    c.disc(72, 70, 50, (32, 78, 160), label=1)
    c.disc(72, 70, 22, (238, 228, 205), label=2)
    c.polygon([(132, 24), (168, 24), (168, 116), (132, 116)], (196, 52, 44), label=3)
    return c


def fixture_colour_junction():
    c = Canvas(160, 120, (214, 70, 52))
    c.polygon([(70, -2), (162, -2), (162, 58), (92, 64)], (40, 140, 80), label=1)
    c.polygon([(92, 64), (162, 58), (162, 122), (58, 122)], (40, 80, 170), label=2)
    return c


def fixture_colour_photo():
    c = Canvas(240, 220, (236, 222, 196))
    motif(c, 10, 5, 1.0)

    def light(x, y, r, g, b):
        k = 0.82 + 0.18 * (x / 240.0) + 0.06 * math.sin(y / 31.0)
        return (r * k, g * k, b * k)

    c.each(light)
    add_gauss(c, Rng(61), 7.0)
    return c


def fixture_flat_motif():
    c = Canvas(240, 220, (236, 222, 196))
    motif(c, 10, 5, 1.0)
    return c


def fixture_flat_motif_matte():
    c = Canvas(320, 240, (70, 150, 90))
    c.polygon([(70, 30), (250, 30), (250, 210), (70, 210)], (244, 238, 226), truth=False)
    motif(c, 75, 35, 0.8)
    add_gauss(c, Rng(21), 4.0)
    return c


def fixture_object_on_backdrop():
    c = Canvas(300, 240, (0, 0, 0))
    c.each(lambda x, y, r, g, b: (150 + 60 * y / 240.0, 160 + 50 * y / 240.0, 175 + 40 * y / 240.0))
    c.fill(lambda x, y: ((x - 150) / 70.0) ** 2 + ((y - 125) / 85.0) ** 2 <= 1.0, (78, 38, 222, 212), (150, 80, 45))
    for k in range(4):
        y = 75 + k * 28
        half = 70.0 * math.sqrt(max(0.0, 1.0 - ((y - 125) / 85.0) ** 2)) - 6
        c.segment(150 - half, y, 150 + half, y, 3.0, (60, 30, 15))
    c.ellipse_outline(150, 125, 30, 24, 3.0, (240, 220, 180))
    add_gauss(c, Rng(23), 3.0)
    return c


def fixture_texture():
    c = Canvas(256, 256, (0, 0, 0))
    rng = Rng(31)
    phase = [rng.uniform() * 6.28 for _ in range(4)]

    def grain(x, y, r, g, b):
        warp = 9.0 * math.sin(y / 23.0 + phase[0]) + 4.0 * math.sin(y / 7.0 + phase[1])
        ring = math.sin((x + warp) / 5.5 + phase[2])
        knot = math.exp(-(((x - 170) ** 2 + (y - 90) ** 2) / 700.0))
        base = 150 + 38 * ring - 60 * knot
        return (base * 1.15, base * 0.85, base * 0.55)

    c.each(grain)
    c.ink = bytearray(c.width * c.height)
    sketch(c, scale=0.9, ox=12, oy=40, width=3.2)
    add_gauss(c, rng, 6.0)
    return c


def fixture_gradient():
    c = Canvas(256, 192, (0, 0, 0))
    c.each(lambda x, y, r, g, b: (250 - 120 * x / 255.0, 245 - 110 * x / 255.0, 240 - 90 * x / 255.0))
    sketch(c, width=2.2)
    return c


def fixture_jpeg():
    c = line_drawing(41)
    jpeg_block(c, 14.0)
    return c


def fixture_jpeg_heavy():
    c = line_drawing(43)
    jpeg_block(c, 30.0)
    return c


def fixture_uneven_light():
    c = line_drawing(51)

    def light(x, y, r, g, b):
        dx = (x - 60) / 256.0
        dy = (y - 40) / 192.0
        f = 1.0 - 0.55 * min(1.0, math.sqrt(dx * dx + dy * dy) * 1.2) - 0.15 * x / 256.0
        return (r * f, g * f, b * f)

    c.each(light)
    add_gauss(c, Rng(51), 3.0)
    return c


def fixture_tiny():
    c = Canvas(12, 9, (255, 255, 255))
    c.segment(2, 4.5, 10, 4.5, 2.0, (0, 0, 0))
    c.segment(6, 1, 6, 8, 2.0, (0, 0, 0))
    return c


def fixture_large_tiled():
    c = Canvas(4200, 240, PAPER)
    for k in range(17):
        sketch(c, scale=1.0, ox=k * 246.0, oy=20, width=2.8)
    return c


def fixture_speckle_cleanup():
    c = line_drawing(71)
    rng = Rng(71)
    c.polyline([(3, 3), (252, 3), (252, 188), (3, 188)], 2.0, INK, closed=True, truth=False)
    for _ in range(140):
        x = 8 + rng.uniform() * 240
        y = 8 + rng.uniform() * 176
        c.disc(x, y, 0.6 + rng.uniform() * 1.4, INK, truth=False)
    add_gauss(c, rng, 4.0)
    return c


def fixture_perspective_page():
    c = Canvas(320, 240, (52, 46, 40))
    quad = [(58.0, 34.0), (272.0, 22.0), (296.0, 214.0), (36.0, 200.0)]
    c.polygon(quad, (240, 236, 228), truth=False)

    def to_quad(u, v):
        top = (quad[0][0] + (quad[1][0] - quad[0][0]) * u, quad[0][1] + (quad[1][1] - quad[0][1]) * u)
        bottom = (quad[3][0] + (quad[2][0] - quad[3][0]) * u, quad[3][1] + (quad[2][1] - quad[3][1]) * u)
        return (top[0] + (bottom[0] - top[0]) * v, top[1] + (bottom[1] - top[1]) * v)

    for k in range(5):
        v = 0.2 + 0.15 * k
        c.polyline([to_quad(0.15 + 0.07 * j, v + 0.04 * math.sin(j)) for j in range(11)], 2.4, INK)
    return c


def fixture_motif_colour_noise():
    c = Canvas(240, 220, (236, 222, 196))
    motif(c, 10, 5, 1.0)
    rng = Rng(61)

    def tint(x, y, r, g, b):
        cb = 8.0 * rng.gauss()
        cr = 8.0 * rng.gauss()
        return (r + 1.402 * cr, g - 0.344136 * cb - 0.714136 * cr, b + 1.772 * cb)

    c.each(tint)
    return c


def shaded_lines(seed, low):
    c = line_drawing(seed)
    c.each(lambda x, y, r, g, b: tuple(v * (1.0 - (1.0 - low) * x / 255.0) for v in (r, g, b)))
    return c


def fixture_uneven_gradient():
    return shaded_lines(71, 0.5)


def fixture_uneven_just_below():
    return shaded_lines(73, 0.9)


def fixture_light_on_dark():
    c = Canvas(256, 192, (0, 0, 0))
    c.each(lambda x, y, r, g, b: (24 + 70 * x / 255.0, 26 + 72 * x / 255.0, 32 + 76 * x / 255.0))
    sketch(c, width=2.6, colour=(238, 236, 226))
    return c


def fixture_brush_stroke():
    c = Canvas(240, 180, PAPER)
    steps = 160
    prev = None
    for k in range(steps + 1):
        t = k / steps
        x = 18.0 + 204.0 * t
        y = 52.0 + 26.0 * math.sin(t * 2.0 * math.pi)
        if prev is not None:
            c.segment(prev[0], prev[1], x, y, 2.0 + 9.0 * math.sin(t * math.pi) ** 2, INK)
        prev = (x, y)
    prev = None
    for k in range(steps + 1):
        a = k / steps * 2.0 * math.pi
        x = 120.0 + 70.0 * math.cos(a)
        y = 128.0 + 30.0 * math.sin(a)
        if prev is not None:
            c.segment(prev[0], prev[1], x, y, 1.6 + 6.0 * (0.5 + 0.5 * math.cos(2.0 * a)), INK)
        prev = (x, y)
    return c


def fixture_corners_curves():
    c = Canvas(240, 180, PAPER)
    star = []
    for k in range(10):
        a = -math.pi / 2.0 + k * math.pi / 5.0
        r = 52.0 if k % 2 == 0 else 22.0
        star.append((66.0 + r * math.cos(a), 84.0 + r * math.sin(a)))
    c.polyline(star, 2.6, INK, closed=True)
    c.ellipse_outline(178, 56, 42, 28, 2.6, INK)
    c.polyline([(126, 162), (146, 112), (166, 162), (186, 112), (206, 162), (226, 112)], 2.6, INK)
    wave = [(14.0 + 2.0 * k, 160.0 + 10.0 * math.sin(k * 0.22)) for k in range(52)]
    c.polyline(wave, 2.6, INK)
    return c


def fill_inside(c):
    w = c.width
    h = c.height
    outside = bytearray(w * h)
    stack = []
    for x in range(w):
        stack.append((x, 0))
        stack.append((x, h - 1))
    for y in range(h):
        stack.append((0, y))
        stack.append((w - 1, y))
    while stack:
        x, y = stack.pop()
        if x < 0 or y < 0 or x >= w or y >= h:
            continue
        i = y * w + x
        if outside[i] or c.ink[i]:
            continue
        outside[i] = 1
        stack.extend(((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)))
    for i in range(w * h):
        c.ink[i] = 0 if outside[i] else 1


def fixture_motif_edges():
    c = Canvas(240, 220, (236, 222, 196))
    motif(c, 10, 5, 1.0)
    fill_inside(c)
    return c


def fixture_gentle_curves():
    c = Canvas(240, 180, PAPER)
    c.disc(72, 90, 56, INK)
    c.disc(186, 52, 30, INK)
    ring = [(184.0 + 42.0 * math.cos(2.0 * math.pi * k / 96), 136.0 + 24.0 * math.sin(2.0 * math.pi * k / 96)) for k in range(96)]
    c.polygon(ring, INK)
    return c


def fixture_pen_hooks():
    c = Canvas(240, 180, PAPER)
    for k in range(4):
        x = 34.0 + 54.0 * k
        r = 2.5 + 1.5 * k
        stem = [(x, 24.0), (x, 120.0)]
        for j in range(1, 13):
            a = math.pi * j / 12.0
            stem.append((x + r - r * math.cos(a), 120.0 + r * math.sin(a)))
        stem.append((x + 2.0 * r + 1.5, 112.0 - 2.0 * k))
        c.polyline(stem, 6.0 + k, INK)
    blot = [(20.0 + 4.0 * k, 156.0 + 5.0 * math.sin(k * 0.9)) for k in range(50)]
    c.polyline(blot, 5.0, INK)
    return c


def fixture_tight_turns():
    c = Canvas(240, 180, PAPER)
    meander = []
    for k in range(10):
        x = 18.0 + 10.0 * k
        down = k % 2 == 0
        meander.append((x, 22.0 if down else 82.0))
        meander.append((x, 82.0 if down else 22.0))
        if k < 9:
            cy = 82.0 if down else 22.0
            for j in range(1, 6):
                a = math.pi * j / 6.0
                meander.append((x + 5.0 - 5.0 * math.cos(a), cy + (5.0 if down else -5.0) * math.sin(a)))
    c.polyline(meander, 2.0, INK)
    spiral = []
    for k in range(150):
        t = k / 149.0 * 3.0 * 2.0 * math.pi
        radius = 6.0 + 4.6 * t / math.pi
        spiral.append((176.0 + radius * math.cos(t), 62.0 + radius * math.sin(t)))
    c.polyline(spiral, 2.0, INK)
    saw = [(16.0 + 6.0 * k, 150.0 + (10.0 if k % 2 else 0.0)) for k in range(36)]
    c.polyline(saw, 1.8, INK)
    return c


TEXTILE_RED = (178, 54, 44)
TEXTILE_INDIGO = (34, 46, 98)
TEXTILE_CREAM = (232, 220, 190)


def textile(width, height, tile):
    c = Canvas(width, height, TEXTILE_RED)
    for ty in range(0, height, tile):
        for tx in range(0, width, tile):
            cx = tx + tile / 2.0
            cy = ty + tile / 2.0
            c.segment(tx + 1.0, ty + 1.0, tx + tile - 1.0, ty + 1.0, 1.6, TEXTILE_CREAM)
            c.segment(tx + 1.0, ty + 1.0, tx + 1.0, ty + tile - 1.0, 1.6, TEXTILE_CREAM)
            c.disc(cx, cy, tile * 0.34, TEXTILE_INDIGO, label=1)
            for k in range(8):
                a = k * math.pi / 4.0
                c.disc(cx + tile * 0.21 * math.cos(a), cy + tile * 0.21 * math.sin(a), tile * 0.08, TEXTILE_CREAM, label=2)
            c.disc(cx, cy, tile * 0.07, TEXTILE_RED, label=3)
    return c


def document_page(width, height):
    c = Canvas(width, height, PAPER)
    sketch(c, scale=0.62, ox=14.0, oy=18.0, width=2.4)
    for k in range(9):
        y = 30.0 + 20.0 * k
        c.segment(186.0, y, 300.0 - 9.0 * (k % 3), y, 2.0, INK)
    c.ellipse_outline(250.0, 196.0, 30.0, 22.0, 3.0, (176, 40, 44))
    c.disc(250.0, 196.0, 9.0, (176, 40, 44), label=1)
    return c


def lit(canvas, fn):
    w = float(canvas.width)
    h = float(canvas.height)
    canvas.each(lambda x, y, r, g, b: tuple(v * fn(x / w, y / h) for v in (r, g, b)))
    return canvas


def textile_light(u, v):
    return 1.0 - 0.28 * u - 0.12 * v - 0.05 * u * u


def document_light(u, v):
    return 1.0 - 0.30 * u - 0.10 * v - 0.06 * v * v


CLEAN_PHOTO_LIST = [
    (
        "clean-textile-gradient",
        lambda: textile(320, 240, 40),
        textile_light,
        "A full-frame block-printed textile, red ground with indigo roundels and cream petals, lit from the top left and falling to 0.55 of the light at the bottom right. Even lighting must remove the gradient and keep the colours.",
    ),
    (
        "clean-document-gradient",
        lambda: document_page(320, 240),
        document_light,
        "A page of dark lines, ruled text and a red seal, lit from the top left and falling to 0.54 of the light at the bottom right. Even lighting must remove the gradient and keep the page's tone.",
    ),
]

CLEAN_PHOTO_LIMITS = {"luminance": 0.03, "hueDegrees": 1.5, "saturation": 0.02, "residualGradient": 0.06}


EXPECT = {
    "motif-edges": {"insetPx": 0.5},
    "gentle-curves": {"maxKinks": 0},
    "corners-curves": {"maxKinks": 1},
    "tight-turns": {"minKinks": 8},
    "brush-stroke": {"selfCrossings": 0},
    "pen-hooks": {"selfCrossings": 0},
}

FIXTURE_LIST = [
    ("line-clean", fixture_line_clean, "A clean line drawing: open strokes, an ellipse, a spiral and a thick underline.", ["line drawing"], "clean-line", {}),
    ("line-gauss-5", fixture_line_gauss(5.0), "The line drawing with Gaussian noise, sigma 5.", ["noise"], "clean-line", {}),
    ("line-gauss-10", fixture_line_gauss(10.0), "The line drawing with Gaussian noise, sigma 10.", ["noise"], "clean-line", {}),
    ("line-gauss-20", fixture_line_gauss(20.0), "The line drawing with Gaussian noise, sigma 20, with the noise removal strength at 0.9 of the measured noise.", ["noise"], "clean-line", {"preprocess": {"denoiseStrength": 0.9}}),
    ("line-impulse", fixture_line_impulse, "The line drawing with 3% salt-and-pepper noise, under a median filter.", ["noise", "median"], "clean-line", {"preprocess": {"denoise": "MEDIAN", "medianRadius": 1}}),
    ("thin-strokes", fixture_thin_strokes, "One-pixel grey strokes on near-white, smoothed by a pinned bilateral filter at twice the measured noise and traced with automatic Canny.", ["thin strokes", "canny"], "clean-line", {"edge": {"engine": "CANNY"}, "preprocess": {"denoise": "BILATERAL", "denoiseStrength": 2.0}}),
    ("flat-motif", fixture_flat_motif, "Flat-colour shapes on a beige ground, traced as filled outlines with Sauvola.", ["flat colour", "outline", "adaptive"], "clean-line", {"edge": {"engine": "ADAPTIVE", "useSauvola": True, "adaptiveRadius": 25}, "output": {"vectorMode": "OUTLINE", "fillClosed": True}}),
    ("flat-motif-matte", fixture_flat_motif_matte, "Flat-colour shapes on a card lying on green cloth, separated by border flood and cropped to the card.", ["flat colour", "matte", "crop"], "clean-line", {"matte": {"mode": "BORDER_FLOOD", "tolerance": 0.2}, "auto": {"mode": "APPLY", "allowCrop": True, "minConfidence": 0.99}}),
    ("object-on-backdrop", fixture_object_on_backdrop, "A glazed pot on a graded studio backdrop, separated by the subject matte.", ["matte", "gradient"], "clean-line", {"matte": {"mode": "SUBJECT", "tolerance": 0.18, "feather": 1.0}}),
    ("texture-wood", fixture_texture, "A sketch drawn over warped wood grain with a knot, traced with XDoG.", ["texture", "xdog"], "clean-line", {"edge": {"engine": "XDOG"}, "cleanup": {"minBlobArea": 40}}),
    ("gradient-sketch", fixture_gradient, "The sketch over a left-to-right paper gradient, traced with Laplacian of Gaussian.", ["gradient", "log"], "clean-line", {"edge": {"engine": "LOG"}}),
    ("jpeg-blocking", fixture_jpeg, "The line drawing after 8x8 DCT quantisation, deblocked, then pinned to anisotropic diffusion at half the measured noise, with width-modulated strokes.", ["jpeg blocking", "anisotropic", "distance"], "clean-line", {"preprocess": {"denoise": "ANISOTROPIC", "denoiseStrength": 0.5}, "cleanup": {"thinning": "GUO_HALL"}, "output": {"modulateWidth": True}}),
    ("uneven-light", fixture_uneven_light, "The line drawing under a vignette and side shading, traced with Sauvola as centrelines.", ["uneven illumination", "adaptive"], "clean-line", {"edge": {"engine": "ADAPTIVE", "useSauvola": True}}),
    ("tiny", fixture_tiny, "A 12x9 cross, the smallest useful input.", ["tiny"], "clean-line", {}),
    ("large-tiled", fixture_large_tiled, "A 4200x240 frieze, long enough that the Kotlin engine tiles denoise and morphology.", ["large", "tiling"], "clean-line", {"preprocess": {"workingLongEdge": 8192}, "cleanup": {"closeRadius": 1}}),
    ("speckle-cleanup", fixture_speckle_cleanup, "The line drawing with dust, a border frame and noise, through every cleanup filter.", ["cleanup"], "clean-line", {"cleanup": {"minBlobArea": 30, "removeBorderTouching": True, "keepLargest": 4, "fillHolesUpTo": 20, "openRadius": 1}}),
    ("line-gauss-2", fixture_line_gauss(2.0), "The line drawing with light Gaussian noise, sigma 2, under automatic noise removal.", ["noise", "noise estimate"], "clean-line", {}),
    ("line-gauss-14", fixture_line_gauss(14.0), "The line drawing with Gaussian noise, sigma 14, where automatic removal reaches the median-then-bilateral mode.", ["noise", "noise estimate"], "clean-line", {}),
    ("line-gauss-10-median", fixture_line_gauss(10.0), "The line drawing with Gaussian noise, sigma 10, pinned to the median filter, whose bilateral follow-up comes from the measured noise.", ["noise", "median"], "clean-line", {"preprocess": {"denoise": "MEDIAN", "medianRadius": 1}}),
    ("jpeg-blocking-auto", fixture_jpeg, "The DCT-quantised drawing under automatic removal: blockiness is measured on the 8-pixel grid and the grid softened first.", ["jpeg blocking", "deblock", "noise estimate"], "clean-line", {}),
    ("jpeg-blocking-heavy", fixture_jpeg_heavy, "A drawing after coarse 8x8 quantisation at twice the noise removal strength.", ["jpeg blocking", "deblock"], "clean-line", {"preprocess": {"denoiseStrength": 2.0}}),
    ("jpeg-blocking-off", fixture_jpeg_heavy, "The coarsely quantised drawing with JPEG deblocking switched off.", ["jpeg blocking"], "clean-line", {"preprocess": {"deblock": False}}),
    ("colour-hole", fixture_colour_hole, "Flat-colour vectorisation of a blue ring around a hole and a red bar: the ring's hole is its own region, so the ring's path carries a hole drawn even-odd.", ["colour regions", "hole"], "clean-line", {"output": {"vectorMode": "COLOUR_REGIONS"}}),
    ("colour-junction", fixture_colour_junction, "Flat-colour vectorisation of three regions meeting at one point inside the frame, with the palette chosen automatically.", ["colour regions", "junction"], "clean-line", {"output": {"vectorMode": "COLOUR_REGIONS"}}),
    ("colour-photo", fixture_colour_photo, "The flat-colour motif photographed under uneven light with sensor noise, vectorised with six colours.", ["colour regions", "noise"], "clean-line", {"output": {"vectorMode": "COLOUR_REGIONS", "colourCount": "K6"}}),
    ("motif-colour-noise", fixture_motif_colour_noise, "The flat-colour motif with noise added to Cb and Cr only, sigma 8, so colour noise removal runs and brightness is kept.", ["colour noise", "chroma"], "clean-line", {"edge": {"engine": "ADAPTIVE", "useSauvola": True, "adaptiveRadius": 25}, "output": {"vectorMode": "OUTLINE", "fillClosed": True}}),
    ("uneven-gradient", fixture_uneven_gradient, "Dark lines on paper lit from the left, falling to half the light on the right, which automatic even lighting flattens with a closing.", ["uneven illumination", "flatten"], "clean-line", {}),
    ("light-on-dark", fixture_light_on_dark, "Light lines on a dark ground that brightens to the right, flattened with an opening.", ["uneven illumination", "flatten", "light on dark"], "clean-line", {}),
    ("uneven-just-below", fixture_uneven_just_below, "Lines on paper losing a tenth of the light across the page, just under the unevenness threshold, so automatic even lighting leaves it alone.", ["uneven illumination", "flatten"], "clean-line", {}),
    ("perspective-page", fixture_perspective_page, "A page photographed at an angle on a dark table, rectified before tracing.", ["perspective"], "clean-line", {"preprocess": {"perspectiveCorrect": True}}),
    ("brush-stroke", fixture_brush_stroke, "Two brush strokes whose width swells and thins, an open wave and a closed loop, traced with pen pressure as filled outlines.", ["variable width", "pen pressure", "curves"], "calligraphy", {}),
    ("corners-curves", fixture_corners_curves, "A five-pointed star and a zigzag with sharp corners beside an ellipse and a gentle wave, so corners and smooth joins are told apart.", ["corners", "curves"], "clean-line", {}),
    ("motif-edges", fixture_motif_edges, "Flat-colour shapes on a beige ground traced as centre lines with the subject matte, so the traced edges must sit on the drawn edges.", ["edge placement", "matte"], "clean-line", {"matte": {"mode": "SUBJECT"}}),
    ("gentle-curves", fixture_gentle_curves, "Two discs and an ellipse traced as filled outlines, whose smooth rims must fit with no corners.", ["curves", "corners"], "clean-line", {"output": {"vectorMode": "OUTLINE", "fillClosed": True}}),
    ("pen-hooks", fixture_pen_hooks, "Four strokes that end in hooks of growing radius and a wavering stroke, traced with pen pressure, whose outlines must not cross themselves.", ["pen pressure", "tight turns"], "calligraphy", {}),
    ("tight-turns", fixture_tight_turns, "A meander with five-pixel hairpins, a tightening spiral and a fine sawtooth, traced as centre lines.", ["tight turns", "curves", "distance"], "clean-line", {}),
]


SUBJECT_CASES = [
    ("line-gauss-20", "jewellery", "no denoise, CLAHE clip 2.5, a 0.8 px stroke and the subject matte"),
    ("line-gauss-20", "metalwork", "brightness, gamma, unsharp masking and CLAHE clip 2.4"),
    ("flat-motif", "jewellery", "fine detail kept on flat shapes with the subject matte"),
    ("flat-motif", "sculpture", "a strong bilateral filter, wide gap bridging and the subject matte"),
    ("flat-motif", "stone-carving", "anisotropic diffusion, CLAHE clip 3 and the flow field"),
    ("object-on-backdrop", "pottery", "the subject matte composited over a graded backdrop"),
    ("texture-wood", "jewellery", "no denoise on grain, tiny blobs kept and a 0.8 px stroke"),
    ("texture-wood", "metalwork", "brightness, gamma and unsharp masking on grain"),
    ("texture-wood", "architecture", "no smoothing, simplify 2 and fit error 3 on a dense skeleton"),
    ("texture-wood", "wood-carving", "anisotropic diffusion and five flow refinements"),
    ("jpeg-blocking", "architecture", "no smoothing and strong simplification on blocky strokes"),
]

BENCH_CASES = [
    ("texture-poisson", "architecture", "a three-pixel skeleton loop through a junction, simplified without smoothing"),
    ("motif-gauss-10", "pottery", "the subject matte over a bilateral filter at strength 0.6"),
    ("motif-gauss-5", "wood-carving", "anisotropic diffusion and CLAHE clip 2.5 into the flow field"),
    ("motif-clean", "logo", "even lighting flattening the flat-colour regions, then XDoG with no denoise and no CLAHE"),
]


def encode(magic, width, height, payload):
    return zlib.compress(magic + struct.pack("<II", width, height) + payload, 9)


def payload_digest(blob):
    return hashlib.sha256(zlib.decompress(blob)).hexdigest()


def build():
    entries = []
    files = {}
    for fid, make, description, covers, style, overrides in FIXTURE_LIST:
        canvas = make()
        image = encode(IMAGE_MAGIC, canvas.width, canvas.height, canvas.rgba())
        truth = encode(TRUTH_MAGIC, canvas.width, canvas.height, bytes(canvas.ink))
        files[f"{fid}.rgba.z"] = image
        files[f"{fid}.truth.z"] = truth
        entries.append(
            {
                "id": fid,
                "description": description,
                "covers": covers,
                "width": canvas.width,
                "height": canvas.height,
                "input": f"inputs/{fid}.rgba.z",
                "truth": f"inputs/{fid}.truth.z",
                "inputSha256": payload_digest(image),
                "truthSha256": payload_digest(truth),
                "style": style,
                "subject": None,
                "overrides": overrides,
                **({"expect": EXPECT[fid]} if fid in EXPECT else {}),
            }
        )
    by_id = {entry["id"]: entry for entry in entries}
    for base, subject, what in SUBJECT_CASES:
        entry = by_id[base]
        entries.append(
            {
                "id": f"{base}@{subject}",
                "description": f"{entry['description']} Traced with the {subject} subject preset: {what}.",
                "covers": ["subject preset", subject],
                "width": entry["width"],
                "height": entry["height"],
                "input": entry["input"],
                "truth": entry["truth"],
                "inputSha256": entry["inputSha256"],
                "truthSha256": entry["truthSha256"],
                "style": entry["style"],
                "subject": subject,
                "overrides": {},
            }
        )
    bench = {image["id"]: image for image in json.loads(BENCH_SET.read_text(encoding="utf-8"))["images"]}
    for image_id, subject, what in BENCH_CASES:
        image = bench[image_id]
        truth = (HERE.parent / "bench" / image["truth"]).read_bytes()
        entries.append(
            {
                "id": f"bench-{image_id}@{subject}",
                "description": f"The benchmark image {image_id}, traced with the {subject} subject preset: {what}.",
                "covers": ["subject preset", subject, "benchmark image"],
                "width": image["width"],
                "height": image["height"],
                "input": f"../bench/{image['input']}",
                "truth": f"../bench/{image['truth']}",
                "inputSha256": image["inputSha256"],
                "truthSha256": payload_digest(truth),
                "style": "clean-line",
                "subject": subject,
                "overrides": {},
            }
        )
    clean = []
    for cid, make, light, description in CLEAN_PHOTO_LIST:
        reference = make()
        image = encode(IMAGE_MAGIC, reference.width, reference.height, lit(make(), light).rgba())
        even = encode(IMAGE_MAGIC, reference.width, reference.height, reference.rgba())
        files[f"{cid}.rgba.z"] = image
        files[f"{cid}.even.z"] = even
        clean.append(
            {
                "id": cid,
                "description": description,
                "width": reference.width,
                "height": reference.height,
                "input": f"inputs/{cid}.rgba.z",
                "evenlyLit": f"inputs/{cid}.even.z",
                "inputSha256": payload_digest(image),
                "evenlyLitSha256": payload_digest(even),
                "options": {"evenLighting": True},
                "limits": CLEAN_PHOTO_LIMITS,
            }
        )
    manifest = {
        "format": "trace-conformance-fixtures@1",
        "generator": "trace-engine/conformance/generate_inputs.py",
        "fixtures": entries,
        "cleanPhoto": clean,
    }
    return json.dumps(manifest, indent=2) + "\n", files


def main():
    parser = argparse.ArgumentParser(description="Write or check the conformance fixture inputs.")
    parser.add_argument("--check", action="store_true", help="fail if the committed inputs differ from a fresh generation")
    args = parser.parse_args()
    text, files = build()
    if args.check:
        problems = []
        current = FIXTURES.read_text(encoding="utf-8").replace("\r\n", "\n") if FIXTURES.exists() else ""
        if current != text:
            problems.append("fixtures.json differs from a fresh generation")
        for name, blob in files.items():
            path = INPUTS / name
            if not path.exists():
                problems.append(f"inputs/{name} is missing")
            elif payload_digest(path.read_bytes()) != payload_digest(blob):
                problems.append(f"inputs/{name} differs from a fresh generation")
        for problem in problems:
            print(problem)
        if problems:
            print("Run python trace-engine/conformance/generate_inputs.py and commit the result.")
            return 1
        print(f"{len(files) // 2} conformance inputs match their generator.")
        return 0
    INPUTS.mkdir(parents=True, exist_ok=True)
    for stale in INPUTS.glob("*.z"):
        if stale.name not in files:
            stale.unlink()
    for name, blob in files.items():
        (INPUTS / name).write_bytes(blob)
    FIXTURES.write_text(text, encoding="utf-8", newline="\n")
    print(f"Wrote {len(files) // 2} fixture inputs, {len(SUBJECT_CASES)} subject cases and {len(BENCH_CASES)} benchmark cases to {INPUTS}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
