# Printing sample labels on Brother printers

FieldTick prints its QR sample labels (see the README) straight to Brother QL and PT label printers over **Wi-Fi / LAN
(raw TCP port 9100)** or **Bluetooth Classic (SPP/RFCOMM)**. The code is the pure-Kotlin module `core/brother`
(protocol, tables, layout geometry, job runner), the Android renderer in `core/qr` (`BrotherLabelRenderer`) and the
app wiring in `app/.../printing` and `ui/printers`.

> **Status: implemented from Brother's published command references and tested with simulated printers only** (unit
> tests with byte-exact golden data and fake sockets / Bluetooth streams). No physical printer has been used yet. The
> checklist at the end says what to verify on hardware.

## Decision: our own encoder, not Brother's SDK, not GPL code

| Option | Licence / terms | Verdict |
|---|---|---|
| **Brother Print SDK for Android** | Proprietary [SDK agreement](https://support.brother.com/g/s/agreement/English/es_mobilesdk.html): only the files listed in `Redist.txt` / `Redist2.txt` may be redistributed, unmodified for module I, and only inside your own software; end users must be prohibited from redistributing the SDK (§2d(i)) and a copy of the agreement must ship with the app; no reverse engineering (§5); you indemnify Brother (§11b); Japanese law and courts (§13). | **Not used.** The end-user restrictions and indemnity do not fit an Apache-2.0 repository that anyone may fork and rebuild, and a binary blob would be a Play-review and supply-chain burden. |
| `brother_ql` (Python, pklaus) and its web UI | GPL-3.0 | **Not ported** (GPL is not compatible with Apache-2.0). Read only as a hint for the community's understanding of the row layout; no code taken. |
| `nbuchwitz/ptouch` (C) | LGPL-2.1 | Not ported. |
| `pt-p710bt-label-maker`, `labelle`, other community drivers | various, mostly unstated or copyleft | Not ported. |
| **Brother's published raster command references** | Documentation "for your own use of your Printer Model": may be used to write software for the printer; must not be copied or redistributed, so the PDFs and their text are **not** in this repository, only the numbers and behaviour needed to talk to the printers, cited below. | **Used.** Clean-room implementation, no new dependency, nothing to add to NOTICE / licensee. |

Documents used (read from Brother's download server; versions as printed on the title page):

| Models | Document |
|---|---|
| QL-800 / 810W / 820NWB | Raster Command Reference v1.01, <https://download.brother.com/welcome/docp100278/cv_ql800_eng_raster_101.pdf> |
| QL-1100 / 1110NWB / 1115NWB | Raster Command Reference v1.00, <https://download.brother.com/welcome/docp100366/cv_ql1100_eng_raster_100.pdf> |
| PT-P900 / P900W / P950NW / P910BT | Raster Command Reference v1.02, <https://download.brother.com/welcome/docp100407/cv_ptp900_eng_raster_102.pdf> |
| PT-E550W / PT-P750W | Raster Command Reference v1.00 (listed on Brother's index; the tape tables were read from a mirror of that PDF) |
| index of all references | <https://support.brother.com/g/s/es/dev/en/command/reference/index.html> |

Secondary reading only (cross-checks, nothing copied): the MIT-licensed protocol notes at
<https://thermal-label.github.io/brother-ql/> and LPrint's `devdocs/BROTHER.md`. The Android local-network rules:
<https://developer.android.com/privacy-and-security/local-network-permission>.

## Supported models

| Model | Family (head, dpi) | Link | Row compression | Notes |
|---|---|---|---|---|
| QL-810W | `QL_720` (720 pins, 300 dpi) | Wi-Fi | yes | two-colour DK-22251 encoded and tested, not offered in the UI |
| QL-820NWB | `QL_720` | Wi-Fi, LAN, Bluetooth | yes | |
| QL-1110NWB, QL-1115NWB | `QL_1296` (1296 pins, 300 dpi) | Wi-Fi, LAN, Bluetooth | yes | 1115NWB takes no 103 mm stock |
| PT-E550W, PT-P750W | `PT_128` (128 pins, 180 dpi) | Wi-Fi | no (not confirmed) | tapes up to 24 mm |
| PT-P900W, PT-P950NW | `PT_560` (560 pins, 360 dpi) | Wi-Fi (P950NW also LAN) | yes | HSe tube 2:1 detected; 36 mm tape |
| PT-P910BT | `PT_560` | Bluetooth | yes | no HSe, no high-resolution/draft |
| PT-P710BT | `PT_128` | Bluetooth | no | **community-reported**: Brother publishes no reference for it; treated like the P750W |

Not supported: USB-only models (QL-800, QL-1100), the Bluetooth-LE-only "Cube" PT-P300BT (no published protocol), TD
series (not implemented), anything over USB.

## Media

Pins are `left / printable / right` margins of the head as the references' "Raster line" tables give them; the encoder
puts the **right** margin first (see "Row layout"). Die-cut printable length in dots at 300 dpi.

* **QL continuous DK rolls:** 12, 29, 38, 50, 54, 62 mm (all QL), 102 mm and 103 mm (QL-11xx; 1115NWB: no 103 mm).
  `QL_720`: 12 = 585/106/29, 29 = 408/306/6, 38 = 295/413/12, 50 = 154/554/12, 54 = 130/590/0, 62 = 12/696/12.
  `QL_1296`: 12 = 1116/106/74, 29 = 940/306/50, 38 = 827/413/56, 50 = 686/554/56, 54 = 662/590/44, 62 = 544/696/56
  (the reference prints 44 as the right margin, which does not add up to 1296; corrected to 56), 102 = 76/1164/56,
  103 = 58/1200/38. Margin 35 to 1500 dots; length 150 (QL-8xx) / 301 (QL-11xx) to 11811 / 35434 dots.
* **QL die-cut:** 17×54 (566), 17×87 (956), 23×23 (202), 29×42 (425), 29×90 (991), 38×90 (991), 39×48 (495), 52×29
  (271), 54×29 (271, QL-8xx only), 60×86 (954), 62×29 (271), 62×100 (1109), 102×51 (526), 102×152 (1660) and 103×164
  (1822) on QL-11xx, round 12 (94), 24 (236) and 58 mm (618). Margin 0, raster lines = printable length. (62×29 /
  62×100 on `QL_1296`: reference 554/696/56 sums to 1306; used 544/696/56.)
* **PT TZe tape:** 3.5 / 6 / 9 / 12 / 18 / 24 mm on all PT, 36 mm on `PT_560`. `PT_560` = 248/48/264, 240/64/256,
  219/106/235, 197/150/213, 155/234/171, 112/320/128, 45/454/61. `PT_128` = 52/24/52, 48/32/48, 39/50/39, 29/70/29,
  8/112/8, 0/128/0.
* **PT HSe heat-shrink tube 2:1** (`PT_560` except P910BT): 5.8, 8.8, 11.7, 17.7, 23.6 mm. HSe 3:1, FLe labels and
  other stock are reported as "not supported" instead of guessed.

The loaded stock is read from the 32-byte status reply (QL: type 4Ah / 4Bh + width + length; PT: width + type byte)
and mapped through these tables; the label is laid out for it ("Whatever is loaded"), or for the stock the user chose.

## Protocol notes (what the encoder sends)

Per job (one label per job so each is cut and a failure leaves exactly the labels done so far): `00` x N (invalidate:
400 QL, 200 PT-560, 100 PT-128) · `ESC @` · `ESC i a 01` (raster mode) · `ESC i ! 00` (status notifications on) ·
`ESC i z` print information (valid flags, media type 0Ah/0Bh QL or 00 PT, width, length, line count, page flag) ·
`ESC i M 40` (auto cut) · `ESC i A 01` · `ESC i K` (QL: cut at end 08, high resolution 40, two-colour 01; PT: half cut 04,
no chain printing 08 on the last page, high resolution 40) · `ESC i d` margin (0 on die-cut) · `M 02/00` (only models
with compression) · raster lines `g 00 n` (QL) / `g nLo nHi` (PT), `Z` for an empty line when compressing, `w 01/02`
for two-colour · `FF` or Control-Z (`1A` ends the last page).

Points where the references disagree with each other or leave room, and what was decided (all to verify on hardware):

* **Row layout / orientation.** The "Raster line" figure puts the first byte next to the *right* margin pins, then the
  printable pins, then the left margin; the encoder fills `right margin | printable | left margin` and mirrors the image
  inside the printable range (as the QL community drivers do). If a label comes out mirrored, `PrintOptions.mirrorAcrossHead`
  is the switch; if it comes out upside down, the printer's *Turn labels upside down* setting rotates by 180 degrees.
  Narrow stock is rotated 90 degrees clockwise to run text along the tape.
* **Bit numbering.** The QL references count bits from 1 ("4bit cut at end" = 08, "7bit" = 40), the PT references give
  masks. Consistent reading: auto cut 40 on both; QL cut at end 08, two-colour 01, high resolution 40.
* **Row command `g` vs `G`.** The PT-P900 reference prints `G` (47h) in one table and 67h in the command list; 67h is used.
* **Media type codes differ** between the status reply (QL 4Ah/4Bh; PT 01/03/11/...) and print information
  (QL 0Ah/0Bh; PT 00/11/17); the encoder uses each family's own.
* **PT model code for the P900W** is printed as 69h ('o') and also as 'i'; the model code is only used to recognise the
  printer, never to refuse a print.
* **Compression.** `M 02` (PackBits) is sent only to models that list it (not QL-800, not PT-128). If a PackBits line
  would not shrink it is sent as literal packets (the reference's "all different" rule: 91 bytes for 90, 71 for 70).
* **Status over raw TCP.** The references describe the "standard TCP/IP port" as the data simply being sent; many printers
  also answer `ESC i S` on port 9100. If a Wi-Fi printer stays silent, printing goes ahead unconfirmed and the app says so;
  over Bluetooth a missing status reply is an error.

## Transports, permissions, discovery

* **Wi-Fi / LAN:** `TcpPrinterLink` on `host:9100`, connect timeout 4 s, one retry, status read with a 3 s timeout,
  completion with 45 s. Discovery uses mDNS/NSD for `_pdl-datastream._tcp`, `_printer._tcp` and `_ipp._tcp`, filtered to
  Brother devices (by service name or TXT record; the print port is always 9100); manual entry (`host` or `host:port`) is
  validated. Discovery runs only while the *Find on Wi-Fi* sheet is open.
* **Android 16 / 17 local network protection:** apps targeting API 37 are blocked from the local network until they hold
  `ACCESS_LOCAL_NETWORK` (Nearby devices group; granted implicitly below API 37; already declared by the app for LAN
  detectors). Printing to a typed-in address asks for it first; discovery on API 37 uses the NSD system picker
  (`FLAG_SHOW_PICKER`), which needs no permission. Blocked TCP shows up as a timeout and blocked UDP as `EPERM`, which
  the link maps to a "permission" message, not "printer unreachable". Nothing is contacted before the permission check.
* **Bluetooth:** only paired devices are listed (no scanning); pairing is done in Android's Bluetooth settings (a button
  opens them). `BLUETOOTH_CONNECT` is requested when needed. RFCOMM connects to the SPP UUID (secure, then insecure
  fallback), two attempts. Messages: Bluetooth off, not paired, out of range, battery low, cover open, wrong roll
  ("Wrong roll: 29 mm continuous roll loaded, this label needs 62 mm continuous roll" with a one-tap "Use ..." layout), no
  media, cutter jam, overheating and the rest of the status bits.

## Label content and layout

Selectable per print and remembered (Settings › Printers and the label sheet): label ID, name, person (the finder's
display name from Settings › Sharing, or the friend's name on imported finds), date and time, **location (off by
default; coordinates rounded to the user's sharing blur; a warning is shown)**, radiation chain ("U-238 series
(indicative)", "Th-232 series", "K-40", "U-238 and Th-232 series", "Cs-137" from the rock spectrum's isotope hint, omitted
when there is none or it is insufficient; only finds with a rock measurement carry the hint, a find with just a
spectrum snapshot gets no chain line), dose rate, note. The QR code is always the find link only (`fieldtick://find/<uuid>?l=<label id>`).

* Wide stock (printable width 45 mm and up, i.e. 50 mm and wider): small QR (about 18 mm) on the left, details to its
  right; a continuous roll gets exactly the length the text needs, die-cut labels shrink the type to a minimum, then
  drop lines from the end, then ellipsise.
* Narrow stock (12 to 38 mm DK, all PT tape) and long die-cut labels: text runs along the tape, QR as tall as the stock
  allows (up to 20 mm) with a few lines beside it. Squarish die-cut labels stack the QR above the text.
* **QR floor:** every module is a whole number of dots and at least 0.4 mm (5 dots at 300 dpi, 6 at 360, 3 at 180).
  ECC M is preferred, ECC L is used where that makes the code fit. On stock too narrow for that (the 12 mm tapes and
  smaller die-cut labels) the QR is left out, the label shows its ID as text, and the sheet says so.
* The preview is the very bitmap that is rasterised (1-bit, thresholded); it is drawn at the printer's own dpi.

## Chain printing, copies, tiled sheets

* **Several labels, one job:** a multi-label print is sent as chain jobs of up to 10 labels (one `ESC @` ... pages separated by
  `FF`, last page `Control-Z`), so the printer feeds no extra leader between labels; a failure resumes at the start of the failed
  chunk. *Cut after each label* = `ESC i A 1`; *Cut at end only* = `ESC i A n` with n = labels in the chunk (QL) or `ESC i A 0`
  plus the no-chain bit on the last page (PT); *Half cut* (PT) = advanced-mode bit 04. Die-cut rolls: one page per die-cut piece.
  Switching chain off prints one job per label. *Copies of each label* repeats each label (bag + sample).
* **Plain paper:** *Tiled for cutting* packs labels of a chosen size (62x29, 50x30, 38x25 mm or custom) into a grid on A4 or
  Letter (by country, changeable), gutter 0 or 2 mm, page margins at least 5 mm, dashed cut guides on the tile edges and
  3 mm into the margin (never across a label), *Start at position n* for part-used sheets, a page pager in the preview.
* **Layout rule (all outputs share one planner):** QR top == cap height of the first line; the QR + text group is top aligned
  on an open roll and centred on fixed-size labels; gutter = one quiet zone; name semibold, dose rate bold with unit, ID bold
  tabular, the rest smaller; type grows to fill the width; an unnamed find ("Find <date>") shows only the time.

## Verify on hardware

0. Android 17 phone first: *Find on Wi-Fi* must show the system picker once (only `_pdl-datastream._tcp` is browsed in picker mode).

1. Add the printer, check "Loaded: ..." matches the roll; try a cover-open and a wrong-roll state.
2. *Test print*: the label must read upright and not mirrored, the QR must scan with a phone camera and with the app
   (the test label's ID resolves to "not on this phone"). Else use *Turn labels upside down* / report the mirror.
3. Margins: nothing cut off at the edges on every stock you own; die-cut labels centred (offsets of 62 mm stock on the
   1296-pin models are corrected from the reference's typo).
4. Batch of 5: every label cut, no overlap, progress correct; pull the power or open the cover half way and check
   retry / skip / stop.
5. Wi-Fi printer that does not answer status: confirm the "unconfirmed" message; PT-P710BT and PT-P900W/E550W: confirm
   the unverified rows of the model table (compression off, status bytes).
6. Android 17 phone: the permission flow for a typed address and the picker for discovery.

## Tests

`core/brother` (59 tests): PackBits golden from the reference example and its fallback, raster-row placement for the 12 /
29 / 62 mm cases, whole-job golden bytes for QL continuous, QL die-cut, PT-P900, PT-128, multi-page and chain flags,
two-colour, high resolution, every status error bit, media detection per model, every geometry adding up to the head width,
layout for every model x medium (QR floor, bounds, encoder validation), client against fake printers (errors, wrong roll,
silent printer, timeouts, drops), TCP loopback and stream links. `core/qr` renders every model x medium with real text
(native graphics) and decodes the printed QR. `app` tests cover the store, link permissions, discovery filtering and whole
batches with retry / skip / wrong-roll switching.
