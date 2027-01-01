"""Tactical face: placeholder built from the shared library, to be redesigned (the over-the-top military field face)."""
from wf.common import *  # noqa: F401,F403


def generate():
    x = begin("tactical", "DIGITAL", switches=("seconds", "date", "ticks"))

    def ticks():
        tick_ring(x, "ticks", 219, 212, T("minute_tick"), 1.6, skip=tuple(range(0, 60, 5)), ambient_alpha=0)
        tick_ring(x, "major", 219, 200, T("hour_tick"), 3.2, count=12, ambient_alpha=150)
    switch(x, "ticks", ticks)
    switch(x, "seconds", lambda: seconds_dash(x, 186))
    time_text(x, 45, 140, 360, 100, 84, weight="BOLD")
    switch(x, "date", lambda: date_text(x, 100, 240, 250, 30, 24, "date"))
    rw, rh = 190, 58
    comp_slot(x, 0, "dose_rate", "slot_dose_rate", (C - rw / 2, 58, rw, rh), "rate", "stacked", shape=rounded(rw, rh, 16), icon=40)
    comp_slot(x, 1, "dose", "slot_dose", (C - rw / 2, 330, rw, rh), "dose", "stacked", shape=rounded(rw, rh, 16), icon=40)
    comp_slot(x, 2, "status", "slot_status", (C - rw / 2, 274, rw, 54), "status", "stacked", shape=rounded(rw, 54, 16), icon=40)
    level_band(x, 3, width=6)
    level_badge(x, 4, (356, 204, 46, 42))
    return end(x)
