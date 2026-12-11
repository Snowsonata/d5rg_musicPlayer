# 更新日志 (Changelog)

本项目遵循 [语义化版本 (SemVer)](https://semver.org/lang/zh-CN/)。

## [v1.0.0] - 计划中
- 暗金主题完整主界面、曲库搜索/收藏/删除、新手引导与免责声明
- 可折叠悬浮球、暂停/继续、进度条拖拽、3-2-1 倒计时、循环播放
- 手机端实时移调/延音比例/左右手分轨/拟人化与交互式两点校准 + 一键测音阶
- 手机端直选 PDF 上传 OMR 服务 + 扫码/链接一键导谱
- GitHub Actions 自动构建签名 Release APK

## [v0.3.0] - 计划中
- Android 核心引擎：纯 Kotlin 离线 MIDI / MusicXML 解析器
- 实时编曲编译器（自动移调、21/36键适配、延音/连击抬手保护、10 指调度）
- Shizuku 10 指底层 `MotionEvent` + 无障碍 `StrokeDescription.continueStroke` 双引擎
- 全机型两点仿射校准数学模型与 JVM 单元测试

## [v0.2.0] - 计划中
- `omr-server/` 五线谱 PDF 识别 FastAPI 后端与拖拽式 Web 工作台
- 内置 36 键 WebAudio 试听校验器 + 局域网/云端二维码一键导谱
- Docker / HuggingFace Spaces 一键部署配置与自动化测试

## [v0.1.0] - 2026-12-11
- 初始化开源仓库结构、MIT 协议与语义化版本规范
- 沉淀三星 Galaxy S25+ 36 键实测归一化基准坐标 (`config/keymap_s25_plus.json`)
- 定义跨平台曲谱交换格式 `IDVPiano Score Schema v2.0` (`docs/SCORE_FORMAT.md`)
- 收录实测示例曲谱（《White Album》与《Canon in D》）
