#!/usr/bin/env python3
"""Send input to an explicit Minecraft window on a dedicated Linux lab display."""
import argparse
import ctypes as c
import ctypes.util
import os
import re
import subprocess
import time


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--window', required=True, type=lambda raw: int(raw, 0))
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument('--focus', action='store_true', help='Focus the explicit window without input')
    action.add_argument('--key', help='X11 keysym such as K or Escape')
    action.add_argument('--move', nargs=2, type=int, metavar=('X', 'Y'), help='Move the pointer without clicking')
    action.add_argument('--click', nargs=2, type=int, metavar=('X', 'Y'), help='Snapshot pixel coordinates relative to window')
    action.add_argument('--scroll', nargs=3, type=int, metavar=('X', 'Y', 'NOTCHES'),
                        help='Scroll down with positive notches, up with negative')
    args = parser.parse_args()
    display = os.environ.get('BORYA_LAB_DISPLAY')
    if not display or display != os.environ.get('DISPLAY') or not re.fullmatch(r':\d+', display) or display in (':0', ':1'):
        parser.error('set DISPLAY and BORYA_LAB_DISPLAY to the same dedicated local test display')
    info = subprocess.check_output(['xwininfo', '-id', hex(args.window)], text=True)
    if not re.search(r'Window id: .*"Minecraft\*? 1\.21\.1', info) or 'Map State: IsViewable' not in info:
        parser.error('window is not visible Minecraft 1.21.1')
    x11 = c.CDLL(ctypes.util.find_library('X11'))
    xt = c.CDLL(ctypes.util.find_library('Xtst'))
    dpy, window, integer, time_ulong = c.c_void_p, c.c_ulong, c.c_int, c.c_ulong
    for lib, name, result, params in (
        (x11, 'XOpenDisplay', dpy, [c.c_char_p]),
        (x11, 'XCloseDisplay', integer, [dpy]),
        (x11, 'XRaiseWindow', integer, [dpy, window]),
        (x11, 'XSetInputFocus', integer, [dpy, window, integer, time_ulong]),
        (x11, 'XSync', integer, [dpy, integer]),
        (x11, 'XStringToKeysym', c.c_ulong, [c.c_char_p]),
        (x11, 'XKeysymToKeycode', c.c_ubyte, [dpy, c.c_ulong]),
        (xt, 'XTestFakeKeyEvent', integer, [dpy, c.c_uint, integer, time_ulong]),
        (xt, 'XTestFakeButtonEvent', integer, [dpy, c.c_uint, integer, time_ulong]),
        (xt, 'XTestFakeMotionEvent', integer, [dpy, integer, integer, integer, time_ulong]),
    ):
        function = getattr(lib, name)
        function.restype, function.argtypes = result, params
    connection = x11.XOpenDisplay(display.encode())
    if not connection:
        parser.error('cannot open lab display')
    try:
        x11.XRaiseWindow(connection, args.window)
        x11.XSetInputFocus(connection, args.window, 2, 0)
        x11.XSync(connection, 0)
        time.sleep(0.15)
        if args.focus:
            return
        if args.key:
            ident = x11.XKeysymToKeycode(connection, x11.XStringToKeysym(args.key.encode()))
            if not ident:
                parser.error('keysym not mapped')
            event = xt.XTestFakeKeyEvent
        else:
            x, y = (args.move or args.click or args.scroll)[:2]
            def value(label):
                return int(re.search(rf'{label}:\s*(-?\d+)', info)[1])
            if not (0 <= x < value('Width') and 0 <= y < value('Height')):
                parser.error('coordinates outside game window')
            xt.XTestFakeMotionEvent(connection, -1, x + value('Absolute upper-left X'), y + value('Absolute upper-left Y'), 0)
            x11.XSync(connection, 0)
            time.sleep(0.15)
            if args.move is not None:
                return
            event, ident = xt.XTestFakeButtonEvent, 1
        count = 1
        if args.scroll:
            notches = args.scroll[2]
            if not 1 <= abs(notches) <= 40:
                parser.error('scroll 1 to 40 notches at a time')
            ident, count = (5 if notches > 0 else 4), abs(notches)
        for _ in range(count):
            event(connection, ident, 1, 0)
            x11.XSync(connection, 0)
            time.sleep(0.05 if args.scroll else 0.2)
            event(connection, ident, 0, 0)
            x11.XSync(connection, 0)
    finally:
        x11.XCloseDisplay(connection)


if __name__ == '__main__':
    main()
