# 更新日志 (Changelog)

本项目遵循 [语义化版本 (SemVer)](https://semver.org/lang/zh-CN/)。

## [v1.0.2] - 2026-12-12
- **修复 Android 16 触控残指锁死问题**：`TouchInjectorService.releaseAll()` 升级为原子 `MotionEvent.ACTION_CANCEL`，并加入 `injectInputEvent` 返回值监控与自动复位恢复机制，彻底防止中途停止或切后台后残留虚拟手指导致后续无法点击
- **修复 Shizuku 僵尸进程泄漏**：在 `ITouchInjectorService.aidl` 中补齐官方 `destroy() = 16777114` 事务码，关闭悬浮窗时干净释放并退出 `touch_injector` 进程
- **增强后台划掉保护**：`FloatingPlayerService.onTaskRemoved` 自动触发 `releaseAll()` 抬起全部按键

## [v1.0.1] - 2026-12-11
- **游戏内悬浮选曲面板 (`🎵 选曲`)**：无需切出游戏即可在悬浮窗展开可滚动曲库列表，支持一键点选切歌、游戏内星标置顶收藏、显示音符数/时长/BPM、自动高亮当前曲目及一键刷新曲库（点击顶部曲名也可快捷呼出）

## [v1.0.0] - 2026-12-11
- **暗金主题完整主界面**：曲库搜索、星标置顶收藏、删除、Shizuku/无障碍双引擎状态与一键切换、新手向导与首次启动免责声明
- **可折叠悬浮球与全功能演奏面板**：支持折叠小圆球、真正暂停/继续、进度条拖拽跳转、3-2-1 倒计时、循环播放、0.65x–1.40x 变速
- **手机端实时调音抽屉**：实时移调 (`-12..+12`)、一键推荐最佳调性、延音按压时长比例 (`70%–100%`)、双手/仅右手/仅左手分轨、拟人化微抖动
- **全机型交互式两点校准**：支持点击左下角低音 `1̣` 与右上角高音 `7̇` 自动仿射定位全屏 36/21 键、方向微调、宽高缩放与一键测音阶 (`1–7`)
- **纯手机 PDF 识别与扫码/链接导谱**：支持手机直选 PDF 上传至可配置的 `omr-server`，以及粘贴网页工作台二维码链接一键导入
- **CI/CD 发布流水线**：新增 `.github/workflows/ci-release.yml`，自动运行前后端测试并构建 Release / Debug APK

## [v0.3.0] - 2026-12-11
- Android 核心引擎：纯 Kotlin 离线 MIDI (SMF 0/1 + CC64 延音踏板) 与 MusicXML (`.mxl/.musicxml` + 连音线合并) 解析器
- 实时 10 指编曲编译器 (`ScoreCompiler`) 与双触控后端（Shizuku UID 2000 `MotionEvent` + 无障碍 `StrokeDescription.continueStroke`）
- 全机型两点仿射校准数学模型 (`KeyLayoutEngine`) 与 JVM 单元测试

## [v0.2.0] - 2026-12-11
- `omr-server/` 五线谱 PDF 识别 FastAPI 后端与拖拽式 WebAudio 36 键试听工作台
- 局域网/云端二维码一键导谱 API + `Dockerfile` / `docker-compose.yml` + pytest 测试套件

## [v0.1.0] - 2026-12-11
- 初始化开源仓库结构、MIT 协议与语义化版本规范
- 沉淀三星 Galaxy S25+ 36 键实测归一化基准坐标 (`config/keymap_s25_plus.json`)
- 定义跨平台曲谱交换格式 `IDVPiano Score Schema v2.0` (`docs/SCORE_FORMAT.md`)
