<p align="center">
  <img src="docs/promo.png" alt="hANDs#dB — 生成 / 歌单 / 封面" width="420">
</p>

<h1 align="center">hANDs#dB — 歌词视频生成器</h1>

<p align="center"><b>把歌变成视频的工具。</b>粘贴链接，自动备齐封面、歌词、翻译和频谱，导出一条能直接发的高级感歌词视频。</p>

<p align="center">
  <a href="https://github.com/hands0513/hANDs-dB/releases/latest"><img alt="最新版" src="https://img.shields.io/github/v/release/hands0513/hANDs-dB?color=111111&label=release"></a>
  <a href="https://hands0513.github.io/hANDs-dB/"><img alt="网页版" src="https://img.shields.io/badge/web-直接打开-111111"></a>
  <img alt="Android" src="https://img.shields.io/badge/Android-APK-111111">
</p>

## 功能

搜索下载、粘贴链接生成、234 种背景效果（按封面适合度自动选）、片头原地渐隐、封面 + 标题、歌单导入、AI MV、社区模板市场、热更新 + 公告。纯黑界面，2K 60fps 离线逐帧导出。

## 下载

到 [Releases](https://github.com/hands0513/hANDs-dB/releases) 下载最新版 **0.1.5.27**（Android 8.0+，直接安装）。桌面 / 网页版后补，网页版可先[直接打开](https://hands0513.github.io/hANDs-dB/)。

## 调用与参考

### 调用的服务 / 接口

- **智谱 AI**（用户自备 Key、本机加密存储、不内嵌）：GLM-4.6V-Flash 看封面、GLM-4.7-Flash 深度思考总结与统筹、CogView-3-Flash 生图、CogVideoX-Flash 图生视频；也支持硅基流动 / 百炼等备用 Key 槽。没填 Key 时全部降级本地规则。
- **音乐平台公开链接**：网易云 / QQ / Spotify / Apple / YouTube 链接解析封面、同步歌词与翻译；公开歌单链接导入。Spotify 走官方 OAuth PKCE（自备 Client ID），网易云不扫码、不收 cookie。
- **歌词与元数据**：Meting、LRCLIB、iTunes Search、Spotify / YouTube oEmbed。
- **离线对齐**：Whisper（tiny 内置，base / small 按需下载）+ ONNX Runtime，音频不上传。
- **AI 文案**：Pollinations 免费接口，或自备 OpenAI 兼容接口。
- **素材**：Wikimedia Commons / Openverse 等 CC0 / 公有领域真实图片。
- **社区与热更新**：自建社区后端 + GitHub Pages / jsDelivr 镜像下发 `hotupdate.json`（模板参数、背景效果、公告、UI 配置）。

### 参考的项目 / 思路

借鉴思路与操作逻辑，不抄代码、图标与素材：

- **MeloX-Android**（GPL-3.0）：只学 UI 操作逻辑——预览跟手展开/收回、底栏液态玻璃透镜、歌词逐字点亮与焦点缩放、列表滑动操作；代码未复用。
- **Remotion**：程序化逐帧渲染视频的思路（本项目为 Kotlin 原生 + MediaCodec 离线逐帧导出）。
- **220 个动画 / shader 仓库调研**：背景效果的原理参考，234 条效果全部自研实现（AGSL RuntimeShader + Canvas 降级），GPL / AGPL / 非商用项目只借原理。
- **歌词视频类产品**：Kirakara、MiliKara、LyricCinema、L1MV、Folia、Versecraft、coverbeat——版式与交互灵感，区别是本项目链接驱动。
- **抖音 Zy0701” 的版式风格**：深蓝夜幕 / 夜海 dB / 紫夜卡片等模板的骨架参考，只学风格规格，不抄素材与文案。
- **美感规则**：提炼自 Hallmark、UI UX Pro Max、Minimalist UI、UI System Discipline 等 skill，喂给 AI 统筹与质检。

## 构建

```bash
# Android（JDK 17 + Android SDK 34，自备签名/模型/ONNX）
bash native/build.sh
```

网页版直接打开 `index.html`。

## 更新日志

完整说明见各 [Release](https://github.com/hands0513/hANDs-dB/releases)。最近几版：

- **0.1.5.27**：MeloX UI 操作逻辑四项、底栏透镜修复、新桌面图标（黑白灰 + 血红）。
- **0.1.5.26**：搜索下载上线，搜索结果固定高度上下滚动、全部结果可滚到。
- **0.1.5.18**：片头修乱，整层不透明统一原地交叉渐隐。
- **0.1.5.15 – 0.1.5.17**：背景效果扩到 234 条、分类二级栏切换，片头定版原地渐隐。
- **0.1.5.14**：弹窗公告、背景分栏、效果热更新、公告栏。

---

歌词、封面、音频版权归原权利方，发布前自行确认授权。
