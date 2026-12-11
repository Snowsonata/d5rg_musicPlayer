# IDVPiano 曲谱文件规范 (`*.idvpiano.json`, Schema v2.0)

为了同时支持 **手机端实时移调/延音/左右手分轨/任意机型校准** 与 **预编译兼容**，本规范以 **音符事件表 (`notes`)** 为核心真相源（同时兼容 v1.0 的 `events` 格式）。

## 1. 文件结构

```json
{
  "schema_version": "2.0",
  "game": "IdentityV_Piano",
  "title": "White Album",
  "meta": {
    "bpm": 74.0,
    "source_format": "pdf_omr",
    "duration_ms": 107870,
    "note_count": 459,
    "tracks": [
      { "id": 0, "name": "右手 (Treble)", "hand": "right" },
      { "id": 1, "name": "左手 (Bass)", "hand": "left" }
    ]
  },
  "notes": [
    { "t": 500, "d": 811, "m": 77, "v": 85, "tr": 0 },
    { "t": 500, "d": 1622, "m": 49, "v": 72, "tr": 1 }
  ]
}
```

### 字段说明
- `notes[i].t` (`Long`): 音符起始时间（毫秒，`>= 0`）
- `notes[i].d` (`Int`): 原始乐谱时值（毫秒，已合并连音线与踏板延音）
- `notes[i].m` (`Int`): 标准 MIDI 音高（`0..127`，无需提前截断到 `48..83`，这样手机端才能无损实时移调与八度折叠！）
- `notes[i].v` (`Int`, 可选): 力度 `1..127`，默认 `80`
- `notes[i].tr` (`Int`, 可选): 分轨/手部编号（`0` = 右手高音谱表，`1` = 左手低音谱表）

> **向后兼容**：Android App 同时完整兼容 v1.0（仅包含 `notes` 且 `m` 在 `48..83` 或包含 `events`）以及直接本地导入的 `.mid` / `.midi` / `.mxl` / `.musicxml` / `.xml`。

## 2. 36 键 / 21 键与全机型两点校准模型

第五人格自由演奏钢琴为规则的 `3 行 × 7 列` 白键网格 + `3 行 × 5 列` 黑键交错布局：
- 低音行 (`row = 2`): `C3 (48) .. B3 (59)`
- 中音行 (`row = 1`): `C4 (60) .. B4 (71)`
- 高音行 (`row = 0`): `C5 (72) .. B5 (83)`

在任意手机或平板上，只需标定 **两个锚点**：
- `P_low1 = (x_c3, y_c3)`：左下角低音 `1̣`（C3）圆心
- `P_high7 = (x_b5, y_b5)`：右上角高音 `7̇`（B5）圆心

即可通过仿射网格公式立即推导出全部 36 键精确坐标：
- 白键列间距 `dx = (x_b5 - x_c3) / 6`
- 白键行间距 `dy = (y_c3 - y_b5) / 2`
- 第 `col (0..6)` 列、第 `row (0..2)` 行白键坐标：`x = x_c3 + col * dx`，`y = y_b5 + row * dy`
- 黑键槽位 `slot ∈ {0.5, 1.5, 3.5, 4.5, 5.5}`：
  - `x = x_c3 + slot * dx`
  - `y = y_b5 + row * dy - blackRowOffsetRatio * dy`（默认 `blackRowOffsetRatio ≈ 0.51`，可在校准界面微调）
