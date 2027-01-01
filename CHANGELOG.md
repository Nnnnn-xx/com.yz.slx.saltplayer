# 更新日志

每次发布前必须在 `CHANGELOG.md` 中添加与 `slxp-plugin-manifest.json` 中 `version` 一致的非空 `## [<version>]` 小节。
`./gradlew packageSlxp` 会将该小节自动写入 `.slxp` 内的 `changelog.md` 以及 GitHub Release 说明（`build/outputs/slxp/release-notes.md`）。

## [1.0.1] - 2026-12-30

- 改为 Hook 椒盐音乐当前曲目 `StateFlow<Song?>` 的写入方法作为权威的切歌信号，不再依赖可能被丢弃的 `MusicController` 歌曲回调。
- 歌词到达但曲目 id 未命中缓存时，改用当前曲目 StateFlow 兜底，避免复用上一首的元数据。

## [1.0.0] - 2026-12-30

- 首次发布：Hook 椒盐音乐的原始歌词文本，并以干净的 `Song` 元数据提交歌词，支持回退核心、自动挂起策略及官方应用图标。
