#!/usr/bin/env python3
"""
FastAPI OMR Server & Drag-and-Drop Web Workbench for d5rg_musicPlayer.
Serves:
  - GET  /                    : Interactive Web Workbench (drag PDF/MIDI/MXL -> WebAudio preview -> QR code)
  - GET  /api/health          : Server & OMR engine health check
  - POST /api/convert         : Convert uploaded PDF / MIDI / MusicXML -> Schema v2.0 .idvpiano.json + QR PNG
  - GET  /api/download/{id}   : Download converted .idvpiano.json (for phone QR scan or Android App direct fetch)
"""

from __future__ import annotations

import base64
import io
import json
import os
import socket
import tempfile
import time
import uuid
from pathlib import Path
from typing import Dict, Optional

import qrcode
from fastapi import FastAPI, File, Form, HTTPException, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, Response

from converter import convert_file_to_schema_v2, detect_omr_engine

BASE_DIR = Path(__file__).resolve().parent
DATA_DIR = Path(os.environ.get("OMR_DATA_DIR", str(BASE_DIR / "data")))
DATA_DIR.mkdir(parents=True, exist_ok=True)
STATIC_DIR = BASE_DIR / "static"

ALLOWED_EXTS = {".pdf", ".mid", ".midi", ".mxl", ".musicxml", ".xml"}
MAX_UPLOAD_MB = int(os.environ.get("OMR_MAX_UPLOAD_MB", "25"))

app = FastAPI(title="第五人格钢琴 OMR 转换服务 & 网页工作台", version="0.2.0")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

# In-memory index of recently converted files: score_id -> {path, filename, created_at}
SCORE_INDEX: Dict[str, dict] = {}


def get_lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def make_qr_base64(text: str) -> str:
    qr = qrcode.QRCode(version=None, box_size=8, border=2)
    qr.add_data(text)
    qr.make(fit=True)
    img = qr.make_image(fill_color="#11131a", back_color="#ffffff")
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return "data:image/png;base64," + base64.b64encode(buf.getvalue()).decode("ascii")


def build_public_base_url(request: Request) -> str:
    override = os.environ.get("PUBLIC_BASE_URL", "").strip().rstrip("/")
    if override:
        return override
    host = request.headers.get("host", "127.0.0.1:8765")
    scheme = request.headers.get("x-forwarded-proto", request.url.scheme)
    # Replace localhost/127.0.0.1 with actual LAN IP so phones on same Wi-Fi can scan the QR!
    if host.startswith("127.0.0.1") or host.startswith("localhost"):
        port_part = ":" + host.split(":")[1] if ":" in host else ""
        host = f"{get_lan_ip()}{port_part}"
    return f"{scheme}://{host}"


@app.get("/", response_class=HTMLResponse)
async def workbench_home():
    index_html = STATIC_DIR / "index.html"
    if not index_html.exists():
        return HTMLResponse("<h1>d5rg_musicPlayer OMR Server Running</h1>")
    return HTMLResponse(index_html.read_text(encoding="utf-8"))


@app.get("/api/health")
async def health(request: Request):
    return {
        "status": "ok",
        "version": app.version,
        "omr_engine": detect_omr_engine("auto"),
        "lan_url": build_public_base_url(request),
        "supported_formats": sorted(ALLOWED_EXTS),
    }


@app.post("/api/convert")
async def convert_endpoint(
    request: Request,
    file: UploadFile = File(...),
    bpm: Optional[float] = Form(default=None),
    title: Optional[str] = Form(default=None),
    dpi: int = Form(default=220),
):
    filename = file.filename or "score.pdf"
    ext = Path(filename).suffix.lower()
    if ext not in ALLOWED_EXTS:
        raise HTTPException(status_code=400, detail=f"不支持的文件类型: {ext}，支持 {sorted(ALLOWED_EXTS)}")

    raw_bytes = await file.read()
    if len(raw_bytes) > MAX_UPLOAD_MB * 1024 * 1024:
        raise HTTPException(status_code=413, detail=f"文件超过限制 ({MAX_UPLOAD_MB} MB)")
    if not raw_bytes:
        raise HTTPException(status_code=400, detail="上传文件为空")

    t0 = time.time()
    try:
        with tempfile.TemporaryDirectory(prefix="d5rg_upload_") as tmp:
            in_path = Path(tmp) / Path(filename).name
            in_path.write_bytes(raw_bytes)
            score = convert_file_to_schema_v2(
                in_path,
                title=title.strip() if title and title.strip() else Path(filename).stem,
                override_bpm=bpm if (bpm and bpm > 0) else None,
                dpi=max(150, min(400, dpi)),
            )
    except Exception as exc:
        raise HTTPException(status_code=422, detail=str(exc))

    score_id = uuid.uuid4().hex[:10]
    safe_stem = "".join(ch if ch.isalnum() or ch in ("_", "-", " ") or "\u4e00" <= ch <= "\u9fff" else "_" for ch in score["title"]).strip() or score_id
    out_filename = f"{safe_stem}.idvpiano.json"
    out_path = DATA_DIR / f"{score_id}.idvpiano.json"
    out_path.write_text(json.dumps(score, ensure_ascii=False, indent=2), encoding="utf-8")

    SCORE_INDEX[score_id] = {
        "path": out_path,
        "filename": out_filename,
        "created_at": time.time(),
    }

    base_url = build_public_base_url(request)
    download_url = f"{base_url}/api/download/{score_id}"
    elapsed_ms = int((time.time() - t0) * 1000)

    return JSONResponse({
        "id": score_id,
        "filename": out_filename,
        "download_url": download_url,
        "qr_png": make_qr_base64(download_url),
        "elapsed_ms": elapsed_ms,
        "score": score,
    })


@app.get("/api/download/{score_id}")
async def download_score(score_id: str):
    meta = SCORE_INDEX.get(score_id)
    path = meta["path"] if meta else (DATA_DIR / f"{score_id}.idvpiano.json")
    filename = meta["filename"] if meta else f"{score_id}.idvpiano.json"
    if not path.exists():
        raise HTTPException(status_code=404, detail="曲谱不存在或已过期")
    return FileResponse(
        path=str(path),
        media_type="application/json; charset=utf-8",
        filename=filename,
    )
