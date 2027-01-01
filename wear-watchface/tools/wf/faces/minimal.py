"""Minimal face: placeholder built from the shared library, to be redesigned (a very clean analog or digital face)."""
from wf.common import *  # noqa: F401,F403


def generate():
    x = begin("minimal", "DIGITAL", switches=("date", "ticks"))
    switch(x, "ticks", lambda: tick_ring(x, "hour_dots", 214, 206, T("hour_tick"), 3, count=12, cap="ROUND", ambient_alpha=150))
    time_text(x, 40, 130, 370, 120, 100)
    switch(x, "date", lambda: date_text(x, 100, 248, 250, 30, SZ_QUIET, "dim"))
    bw, bh = 200, 44
    comp_slot(x, 0, "dose_rate", "slot_dose_rate", (C - bw / 2, 78, bw, bh), "rate", "quiet", shape=rounded(bw, bh, 18), icon=34)
    comp_slot(x, 1, "dose", "slot_dose", (C - bw / 2, 300, bw, bh), "dose", "quiet", shape=rounded(bw, bh, 18), icon=34)
    level_band(x, 3, width=4)
    level_badge(x, 4, (356, 204, 46, 42))
    return end(x)
