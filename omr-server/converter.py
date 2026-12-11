#!/usr/bin/env python3
"""
Core score converter for d5rg_musicPlayer (Schema v2.0).
Converts Five-Line Staff PDFs (via homr / audiveris / oemer OMR),
MusicXML (.mxl/.xml/.musicxml), or MIDI (.mid/.midi) into lossless
Schema v2.0 .idvpiano.json preserving raw MIDI pitches, tie/pedal durations,
and left/right hand track tags so the Android app can perform real-time
transposition, sustain scaling, hand filtering, and universal calibration.
"""

from __future__ import annotations

import shutil
import subprocess
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import mido
import music21
import pymupdf

MIDI_MIN_36 = 48  # C3
MIDI_MAX_36 = 83  # B5


@dataclass
class NoteItem:
    start_ms: float
    duration_ms: float
    midi: int
    velocity: int = 80
    track: int = 0


def _venv_bin(name: str) -> Optional[str]:
    cand = Path(sys.executable).parent / name
    return str(cand) if cand.exists() else None


def _find_audiveris() -> Optional[str]:
    for p in (
        shutil.which("audiveris"),
        "/Applications/Audiveris.app/Contents/MacOS/Audiveris",
        "/opt/homebrew/bin/audiveris",
        "/usr/local/bin/audiveris",
    ):
        if p and Path(p).exists():
            return p
    return None


def detect_omr_engine(preferred: str = "auto") -> Optional[str]:
    available = {
        "homr": _venv_bin("homr") or shutil.which("homr"),
        "audiveris": _find_audiveris(),
        "oemer": _venv_bin("oemer") or shutil.which("oemer"),
    }
    if preferred != "auto":
        return preferred if available.get(preferred) else None
    for name in ("homr", "audiveris", "oemer"):
        if available[name]:
            return name
    return None


def render_pdf_to_pngs(pdf_path: Path, out_dir: Path, dpi: int = 220) -> List[Path]:
    doc = pymupdf.open(str(pdf_path))
    pages: List[Path] = []
    mat = pymupdf.Matrix(dpi / 72.0, dpi / 72.0)
    for i, page in enumerate(doc):
        pix = page.get_pixmap(matrix=mat, alpha=False)
        img_path = out_dir / f"page_{i + 1:03d}.png"
        pix.save(str(img_path))
        pages.append(img_path)
    doc.close()
    return pages


def run_omr(pdf_path: Path, work_dir: Path, engine: str = "auto", dpi: int = 220) -> Tuple[List[Path], str]:
    resolved = detect_omr_engine(engine)
    if not resolved:
        raise RuntimeError("未检测到本地 OMR 引擎 (homr / audiveris / oemer)，请安装 homr 后重试。")

    if resolved == "audiveris":
        exe = _find_audiveris()
        assert exe is not None
        out_dir = work_dir / "audiveris_out"
        out_dir.mkdir(parents=True, exist_ok=True)
        proc = subprocess.run([exe, "-batch", "-export", "-output", str(out_dir), str(pdf_path)], capture_output=True, text=True)
        xmls = sorted(list(out_dir.rglob("*.mxl")) + list(out_dir.rglob("*.musicxml")) + list(out_dir.rglob("*.xml")))
        if not xmls:
            raise RuntimeError(f"Audiveris 识别失败: {proc.stderr[-500:]}")
        return xmls, resolved

    pages_dir = work_dir / "pages"
    pages_dir.mkdir(parents=True, exist_ok=True)
    imgs = render_pdf_to_pngs(pdf_path, pages_dir, dpi=dpi)
    exe = _venv_bin(resolved) or shutil.which(resolved)
    assert exe is not None

    xmls: List[Path] = []
    for idx, img in enumerate(imgs, 1):
        if resolved == "homr":
            proc = subprocess.run([exe, str(img)], cwd=str(pages_dir), capture_output=True, text=True)
            cand = img.with_suffix(".musicxml")
            if not cand.exists():
                matches = sorted(pages_dir.glob(f"{img.stem}*.musicxml")) + sorted(pages_dir.glob(f"{img.stem}*.xml"))
                cand = matches[0] if matches else cand
            if not cand.exists():
                raise RuntimeError(f"homr 第 {idx} 页识别失败: {proc.stderr[-500:]}")
            xmls.append(cand)
        elif resolved == "oemer":
            page_out = work_dir / f"oemer_{idx:03d}"
            page_out.mkdir(parents=True, exist_ok=True)
            proc = subprocess.run([exe, "-o", str(page_out), str(img)], capture_output=True, text=True)
            matches = sorted(page_out.glob("*.musicxml")) + sorted(page_out.glob("*.xml"))
            if not matches:
                raise RuntimeError(f"oemer 第 {idx} 页识别失败: {proc.stderr[-500:]}")
            xmls.append(matches[0])
    return xmls, resolved


def parse_musicxml(xml_paths: List[Path], override_bpm: Optional[float] = None, default_bpm: float = 92.0) -> Tuple[List[NoteItem], float]:
    all_notes: List[NoteItem] = []
    time_offset_ms = 0.0
    detected_bpm = override_bpm or default_bpm

    for xml_path in xml_paths:
        score = music21.converter.parse(str(xml_path))
        try:
            score = score.stripTies(inPlace=False)
        except Exception:
            pass

        tempos: List[Tuple[float, float]] = []
        if override_bpm is not None and override_bpm > 0:
            tempos = [(0.0, float(override_bpm))]
            detected_bpm = float(override_bpm)
        else:
            for mm in score.recurse().getElementsByClass(music21.tempo.MetronomeMark):
                val = mm.getQuarterBPM()
                if val and val > 0:
                    tempos.append((float(mm.getOffsetInHierarchy(score)), float(val)))
            tempos.sort(key=lambda t: t[0])
            if tempos:
                detected_bpm = tempos[0][1]
            else:
                tempos = [(0.0, default_bpm)]

        def ql_to_ms(ql: float) -> float:
            ms = 0.0
            prev = 0.0
            curr_bpm = tempos[0][1]
            for t_ql, t_bpm in tempos:
                if t_ql >= ql:
                    break
                if t_ql > prev:
                    ms += (t_ql - prev) * (60000.0 / curr_bpm)
                    prev = t_ql
                curr_bpm = t_bpm
            ms += max(0.0, ql - prev) * (60000.0 / curr_bpm)
            return ms

        page_max_end = 0.0
        parts = list(score.parts) if score.parts else [score]
        for p_idx, part in enumerate(parts):
            flat = part.flatten()
            hand_track = 0 if p_idx == 0 else 1
            for el in flat.notes:
                st_ql = float(el.offset)
                dur_ql = float(el.quarterLength)
                if dur_ql <= 0:
                    dur_ql = 0.125
                st_ms = ql_to_ms(st_ql)
                end_ms = ql_to_ms(st_ql + dur_ql)
                dur_ms = max(25.0, end_ms - st_ms)
                page_max_end = max(page_max_end, end_ms)

                vel = 80
                if getattr(el, "volume", None) and el.volume.velocity is not None:
                    vel = int(el.volume.velocity)

                if isinstance(el, music21.note.Note):
                    all_notes.append(NoteItem(time_offset_ms + st_ms, dur_ms, int(el.pitch.midi), vel, hand_track))
                elif isinstance(el, music21.chord.Chord):
                    for p in el.pitches:
                        all_notes.append(NoteItem(time_offset_ms + st_ms, dur_ms, int(p.midi), vel, hand_track))

        page_span_ms = max(page_max_end, ql_to_ms(float(score.highestTime)))
        time_offset_ms += page_span_ms

    all_notes.sort(key=lambda n: (n.start_ms, n.midi))
    return all_notes, detected_bpm


def parse_midi(midi_path: Path, override_bpm: Optional[float] = None, use_pedal: bool = True) -> Tuple[List[NoteItem], float]:
    mid = mido.MidiFile(str(midi_path))
    tpb = mid.ticks_per_beat
    abs_events: List[Tuple[int, int, mido.Message]] = []
    for t_idx, track in enumerate(mid.tracks):
        abs_tick = 0
        for msg in track:
            abs_tick += msg.time
            abs_events.append((abs_tick, t_idx, msg))
    abs_events.sort(key=lambda x: x[0])

    tempo = 500000
    first_bpm: Optional[float] = None
    last_tick = 0
    curr_ms = 0.0
    active: Dict[Tuple[int, int], List[Tuple[float, int, int]]] = {}
    pedaled: Dict[int, List[Tuple[float, int, int, int]]] = {}
    pedal_down: Dict[int, bool] = {}
    notes: List[NoteItem] = []

    for abs_tick, t_idx, msg in abs_events:
        dt = abs_tick - last_tick
        if dt > 0:
            curr_ms += mido.tick2second(dt, tpb, tempo) * 1000.0
            last_tick = abs_tick
        if msg.type == "set_tempo":
            tempo = msg.tempo
            if first_bpm is None:
                first_bpm = round(mido.tempo2bpm(tempo), 2)
        elif msg.type == "control_change" and msg.control == 64 and use_pedal:
            ch = msg.channel
            down = msg.value >= 64
            if pedal_down.get(ch, False) and not down:
                for st, m_val, vel, tr in pedaled.get(ch, []):
                    notes.append(NoteItem(st, max(25.0, curr_ms - st), m_val, vel, tr))
                pedaled[ch] = []
            pedal_down[ch] = down
        elif msg.type == "note_on" and msg.velocity > 0:
            if getattr(msg, "channel", 0) == 9:
                continue
            key = (msg.channel, msg.note)
            if use_pedal and msg.channel in pedaled:
                rem = []
                for st, m_val, vel, tr in pedaled[msg.channel]:
                    if m_val == msg.note:
                        notes.append(NoteItem(st, max(25.0, curr_ms - st), m_val, vel, tr))
                    else:
                        rem.append((st, m_val, vel, tr))
                pedaled[msg.channel] = rem
            active.setdefault(key, []).append((curr_ms, msg.velocity, t_idx))
        elif msg.type == "note_off" or (msg.type == "note_on" and msg.velocity == 0):
            if getattr(msg, "channel", 0) == 9:
                continue
            stack = active.get((msg.channel, msg.note))
            if stack:
                st, vel, tr = stack.pop(0)
                if use_pedal and pedal_down.get(msg.channel, False):
                    pedaled.setdefault(msg.channel, []).append((st, msg.note, vel, tr))
                else:
                    notes.append(NoteItem(st, max(25.0, curr_ms - st), msg.note, vel, tr))

    for (_, m_val), stack in active.items():
        for st, vel, tr in stack:
            notes.append(NoteItem(st, max(50.0, curr_ms - st), m_val, vel, tr))
    for _, plist in pedaled.items():
        for st, m_val, vel, tr in plist:
            notes.append(NoteItem(st, max(50.0, curr_ms - st), m_val, vel, tr))

    bpm = first_bpm or 120.0
    if override_bpm is not None and override_bpm > 0:
        scale = bpm / float(override_bpm)
        for n in notes:
            n.start_ms *= scale
            n.duration_ms *= scale
        bpm = float(override_bpm)

    # Normalize tracks into 0 (right/higher pitch) and 1 (left/lower pitch)
    distinct_tracks = sorted({n.track for n in notes})
    if len(distinct_tracks) == 2:
        avg_pitch = {
            tr: sum(n.midi for n in notes if n.track == tr) / max(1, sum(1 for n in notes if n.track == tr))
            for tr in distinct_tracks
        }
        right_tr = max(distinct_tracks, key=lambda tr: avg_pitch[tr])
        for n in notes:
            n.track = 0 if n.track == right_tr else 1
    else:
        for n in notes:
            n.track = 0 if n.midi >= 60 else 1

    notes.sort(key=lambda n: (n.start_ms, n.midi))
    return notes, bpm


def recommend_transpose(notes: List[NoteItem]) -> Tuple[int, float]:
    if not notes:
        return 0, 1.0
    mid_center = (MIDI_MIN_36 + MIDI_MAX_36) / 2.0
    best_shift = 0
    best_score = (-1, -1e9)
    for shift in range(-12, 13):
        in_range = sum(1 for n in notes if MIDI_MIN_36 <= n.midi + shift <= MIDI_MAX_36)
        avg_dist = sum(abs((n.midi + shift) - mid_center) for n in notes) / len(notes)
        score = (in_range, -avg_dist - 0.12 * abs(shift))
        if score > best_score:
            best_score = score
            best_shift = shift
    ratio = best_score[0] / len(notes)
    return best_shift, round(ratio, 4)


def convert_file_to_schema_v2(
    file_path: Path,
    title: Optional[str] = None,
    override_bpm: Optional[float] = None,
    omr_engine: str = "auto",
    dpi: int = 220,
) -> dict:
    ext = file_path.suffix.lower()
    source_format = ext.lstrip(".")
    used_engine: Optional[str] = None

    if ext == ".pdf":
        with tempfile.TemporaryDirectory(prefix="d5rg_omr_") as tmp:
            xmls, used_engine = run_omr(file_path, Path(tmp), engine=omr_engine, dpi=dpi)
            notes, bpm = parse_musicxml(xmls, override_bpm=override_bpm)
        source_format = f"pdf_{used_engine}"
    elif ext in (".mxl", ".musicxml", ".xml"):
        notes, bpm = parse_musicxml([file_path], override_bpm=override_bpm)
    elif ext in (".mid", ".midi"):
        notes, bpm = parse_midi(file_path, override_bpm=override_bpm)
    else:
        raise ValueError(f"不支持的文件格式: {ext}")

    if not notes:
        raise ValueError("未从文件中解析出任何有效音符。")

    min_t = min(n.start_ms for n in notes)
    lead_in_ms = 400.0
    note_dicts = []
    for n in notes:
        note_dicts.append({
            "t": int(round((n.start_ms - min_t) + lead_in_ms)),
            "d": max(25, int(round(n.duration_ms))),
            "m": int(n.midi),
            "v": int(n.velocity),
            "tr": int(n.track),
        })

    duration_ms = max(item["t"] + item["d"] for item in note_dicts)
    rec_shift, rec_ratio = recommend_transpose(notes)
    native_ratio = round(sum(1 for n in notes if MIDI_MIN_36 <= n.midi <= MIDI_MAX_36) / len(notes), 4)

    return {
        "schema_version": "2.0",
        "game": "IdentityV_Piano",
        "title": title or file_path.stem,
        "meta": {
            "bpm": round(bpm, 2),
            "source_format": source_format,
            "omr_engine": used_engine,
            "duration_ms": duration_ms,
            "note_count": len(note_dicts),
            "native_36key_ratio": native_ratio,
            "recommended_transpose": rec_shift,
            "recommended_36key_ratio": rec_ratio,
            "tracks": [
                {"id": 0, "name": "右手 (高音)", "hand": "right"},
                {"id": 1, "name": "左手 (低音)", "hand": "left"},
            ],
        },
        "notes": note_dicts,
    }
