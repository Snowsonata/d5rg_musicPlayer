import io
import tempfile
from pathlib import Path

import mido
import music21
from fastapi.testclient import TestClient

from app import app

client = TestClient(app)


def _make_sample_midi_bytes() -> bytes:
    mid = mido.MidiFile(ticks_per_beat=480)
    tr = mido.MidiTrack()
    mid.tracks.append(tr)
    tr.append(mido.MetaMessage("set_tempo", tempo=500000, time=0))
    # Pedaled bass chord + melody
    tr.append(mido.Message("control_change", control=64, value=127, time=0))
    tr.append(mido.Message("note_on", note=50, velocity=75, time=0))
    tr.append(mido.Message("note_off", note=50, velocity=0, time=240))
    tr.append(mido.Message("note_on", note=74, velocity=95, time=0))
    tr.append(mido.Message("note_off", note=74, velocity=0, time=240))
    tr.append(mido.Message("control_change", control=64, value=0, time=480))
    buf = io.BytesIO()
    mid.save(file=buf)
    return buf.getvalue()


def _make_sample_musicxml_bytes() -> bytes:
    s = music21.stream.Score()
    p1 = music21.stream.Part()
    p1.append(music21.tempo.MetronomeMark(number=80))
    n1 = music21.note.Note("C5", quarterLength=1.0)
    n1.tie = music21.tie.Tie("start")
    n2 = music21.note.Note("C5", quarterLength=1.0)
    n2.tie = music21.tie.Tie("stop")
    p1.append([n1, n2])
    s.append(p1)
    with tempfile.NamedTemporaryFile(suffix=".musicxml") as tmp:
        s.write("musicxml", fp=tmp.name)
        return Path(tmp.name).read_bytes()


def test_health_and_home():
    r = client.get("/api/health")
    assert r.status_code == 200
    body = r.json()
    assert body["status"] == "ok"
    assert ".pdf" in body["supported_formats"]

    home = client.get("/")
    assert home.status_code == 200
    assert "第五人格钢琴" in home.text


def test_convert_midi_and_download():
    raw = _make_sample_midi_bytes()
    r = client.post(
        "/api/convert",
        files={"file": ("test_song.mid", raw, "audio/midi")},
        data={"title": "Test MIDI"},
    )
    assert r.status_code == 200, r.text
    payload = r.json()
    assert payload["score"]["schema_version"] == "2.0"
    assert payload["score"]["title"] == "Test MIDI"
    assert payload["qr_png"].startswith("data:image/png;base64,")
    notes = payload["score"]["notes"]
    assert len(notes) == 2
    # Bass note D3 sustained via CC64 pedal (~1000ms)
    bass = [n for n in notes if n["m"] == 50][0]
    assert bass["d"] >= 950

    dl = client.get(f"/api/download/{payload['id']}")
    assert dl.status_code == 200
    assert dl.json()["title"] == "Test MIDI"


def test_convert_musicxml_ties():
    raw = _make_sample_musicxml_bytes()
    r = client.post(
        "/api/convert",
        files={"file": ("ties.musicxml", raw, "application/xml")},
    )
    assert r.status_code == 200, r.text
    notes = r.json()["score"]["notes"]
    # Tied C5 quarters at 80 BPM -> single ~1500ms note
    assert len(notes) == 1
    assert abs(notes[0]["d"] - 1500) < 20
