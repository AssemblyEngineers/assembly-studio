#!/usr/bin/env python3
"""Draws the background of the disk image's window as background.svg.

The window is the app icon's half drawn block, close up. Its front edge runs down the middle: the
app sits on the solid face, Applications on the drawn one, and the arrow goes around the corner.

background.png and background@2x.png are the drawing at 720 by 480 and 1440 by 960 pixels. Export
them again, from a browser for example, after a change here.
"""
import pathlib

W, H = 720, 480            # what Finder shows, in points
APP, FOLDER, ROW = 206, 514, 186   # icon centers
C, HALF, TOP = 360, 300, 104       # front edge, half width and front corner of the block
RISE = HALF * 0.57735      # isometric edges climb 30 degrees
EDGE = HALF / 0.866025     # every edge of the block is this long
BOTTOM = TOP + EDGE
N = 8                      # blocks along an edge


def right(u, v):
    """A point on the drawn face: u along the ground, v down, both 0 to 1."""
    return C + HALF * u, TOP - RISE * u + EDGE * v


def top(u, v):
    """A point on the top: u toward the right corner, v toward the left one."""
    return C + HALF * (u - v), TOP - RISE * (u + v)


def path(*points, close=True):
    return "M" + "L".join(f"{x:.2f} {y:.2f}" for x, y in points) + ("Z" if close else "")


def beyond(a, b, by):
    """The stretch of a line past b."""
    length = ((b[0] - a[0]) ** 2 + (b[1] - a[1]) ** 2) ** 0.5
    return b[0] + (b[0] - a[0]) / length * by, b[1] + (b[1] - a[1]) / length * by


def draw():
    left_far_top, left_far_bottom = (C - HALF, TOP - RISE), (C - HALF, BOTTOM - RISE)
    corner, foot, back = (C, TOP), (C, BOTTOM), top(1, 1)
    far_top, far_bottom = right(1, 0), right(1, 1)

    solid = path(left_far_top, corner, foot, left_far_bottom)
    solid_top = path(left_far_top, corner, back)
    drawn = path(corner, far_top, far_bottom, foot)
    drawn_top = path(corner, far_top, back)

    grid = "".join(path(right(i / N, 0), right(i / N, 1), close=False)
                   + path(right(0, i / N), right(1, i / N), close=False) for i in range(1, N))
    # Only the half of the top right of the front edge is drawn.
    top_grid = "".join(path(top(i / N, 0), top(i / N, i / N), close=False)
                       + path(top(i / N, i / N), top(1, i / N), close=False) for i in range(1, N))
    seams = "".join(path((C - HALF * i / N, TOP - RISE * i / N), (C - HALF * i / N, BOTTOM - RISE * i / N),
                         close=False)
                    + path((C, TOP + EDGE * i / N), (C - HALF, TOP - RISE + EDGE * i / N), close=False)
                    for i in range(1, N))

    guides = ""
    for k, (a, b, by) in enumerate(((far_bottom, foot, 74), (foot, far_bottom, 74), (far_top, far_bottom, 92))):
        end = beyond(a, b, by)
        guides += (f'<linearGradient id="g{k}" gradientUnits="userSpaceOnUse" x1="{b[0]:.1f}" y1="{b[1]:.1f}" '
                   f'x2="{end[0]:.1f}" y2="{end[1]:.1f}"><stop stop-color="#fff" stop-opacity=".8"/>'
                   f'<stop offset="1" stop-color="#fff" stop-opacity="0"/></linearGradient>'
                   f'<path d="{path(b, end, close=False)}" stroke="url(#g{k})" stroke-width="2.5"/>')

    # The arrow starts beside the app, turns at the front edge and ends beside the folder.
    reach, turn = 72, ROW + 34
    lift = reach * 0.57735
    tip = (C + reach, turn - lift)
    head = path((tip[0] - 9.5, tip[1] - 5.5), tip, (tip[0] - 9.5, tip[1] + 16.5), close=False)

    plates = ""
    for x, drawn_plate in ((APP, False), (FOLDER, True)):
        outline = ' stroke="#fff" stroke-width="1.5"' if drawn_plate else ""
        plates += f'<rect x="{x - 66}" y="{ROW + 70}" width="132" height="25" rx="3" fill="#ee5b45"{outline}/>'

    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}" fill="none" stroke-linejoin="round">
<defs>
<linearGradient id="ground" gradientUnits="userSpaceOnUse" x1="120" y1="0" x2="600" y2="{H}"><stop stop-color="#e8432f"/><stop offset="1" stop-color="#7a0f2b"/></linearGradient>
<radialGradient id="glow" gradientUnits="userSpaceOnUse" cx="60" cy="20" r="520"><stop stop-color="#ff8a5c" stop-opacity=".9"/><stop offset="1" stop-color="#ff8a5c" stop-opacity="0"/></radialGradient>
<linearGradient id="solid" gradientUnits="userSpaceOnUse" x1="{C - HALF}" y1="0" x2="{C}" y2="0"><stop stop-color="#ffe4db"/><stop offset="1" stop-color="#fabaab"/></linearGradient>
<linearGradient id="drawn" gradientUnits="userSpaceOnUse" x1="{C}" y1="0" x2="{C + HALF}" y2="0"><stop stop-color="#fff" stop-opacity=".15"/><stop offset="1" stop-color="#fff" stop-opacity=".05"/></linearGradient>
<filter id="blur" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="20"/></filter>
</defs>
<path d="M0 0H{W}V{H}H0Z" fill="url(#ground)"/><path d="M0 0H{W}V{H}H0Z" fill="url(#glow)"/>
<path d="{path(left_far_bottom, foot, (C, BOTTOM + 40), (C - HALF + 40, BOTTOM - RISE + 50))}" fill="#4a0716" opacity=".55" filter="url(#blur)"/>
<path d="{drawn}" fill="url(#drawn)"/><path d="{drawn_top}" fill="#fff" fill-opacity=".24"/>
<path d="{grid}" stroke="#fff" stroke-opacity=".13"/><path d="{top_grid}" stroke="#fff" stroke-opacity=".18"/>
<path d="{solid}" fill="url(#solid)"/><path d="{seams}" stroke="#c4412f" stroke-opacity=".10"/>
<path d="{solid_top}" fill="#fffaf8"/>
{guides}
<path d="{drawn}" stroke="#fff" stroke-width="4"/>
<path d="{path((C - reach, turn - lift), (C, turn), close=False)}" stroke="#d2341f" stroke-width="4" stroke-linecap="round"/>
<path d="{path((C, turn), tip, close=False)}{head}" stroke="#fff" stroke-width="4" stroke-linecap="round"/>
{plates}
</svg>
'''


if __name__ == "__main__":
    pathlib.Path(__file__).with_name("background.svg").write_text(draw(), encoding="utf-8")
