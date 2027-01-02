<p align="center">
  <img src="docs/promo.png" alt="hANDs#dB" width="420">
</p>

<h1 align="center">hANDs#dB</h1>

<p align="center"><b>把歌变成视频。</b></p>

<p align="center">搜到歌，点一下。封面、歌词、翻译、真实频谱自动备齐，选个模板和背景，导出一条能直接发的歌词视频——全在手机上，不用开电脑剪辑软件。预览什么样，导出就什么样。</p>

<p align="center">
  <a href="https://github.com/hands0513/hANDs-dB/releases/latest"><img alt="最新版" src="https://img.shields.io/github/v/release/hands0513/hANDs-dB?color=111111&label=release"></a>
  <a href="https://hands0513.github.io/hANDs-dB/"><img alt="网页版" src="https://img.shields.io/badge/web-直接打开-111111"></a>
  <img alt="Android" src="https://img.shields.io/badge/Android-APK-111111">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-原生-111111">
</p>

<p align="center">试用 · 主要功能 · 工作原理 · 快速开始 · AI 服务 · 已知限制 · 开发 · 调用与参考</p>

---

## ⚡ 试用

到 [Releases](https://github.com/hands0513/hANDs-dB/releases/latest) 下载最新版 **0.1.6.3** APK（Android 8.0+，直接安装），或打开[网页版](https://hands0513.github.io/hANDs-dB/)。桌面版停在 0.1.5.8，当前专注 Android。

三步出片：① 生成页搜歌，或粘贴链接（网易云 / QQ / Spotify / Apple / YouTube）；② 选模板和背景，预览里立刻看到效果；③ 点右下「导出」。之后在 设置 → 关于 → 检查更新 里升级，模板、背景效果和公告走热更新，不用重装。

## ✨ 主要功能

### 🎬 手机端工作室

- **改了立刻看见**：预览常驻置顶，模板、背景、片头点选即时生效；弹出栏不挡预览，不用关掉再看。
- **只有四栏**：生成 / 歌单 / 社区 / 我的。默认黑白灰平面界面，底栏滑动自动隐藏、点一下恢复，屏幕留给视频。
- **搜歌不用切应用**：搜索下载就在歌曲栏里，放大镜搜歌、音源下拉切换；歌单里点一首，歌词自动生成、音频自动下载载入。接口与账号收进 设置 → 搜索设置，不挡路。
- **模板和背景随便换**：模板、背景、片头、音源都是弹出选择；背景效果分类滚动，同模板不同配色已去重，配色自动提取封面主色，含 Shader 完整视频模板。
- **片头像推歌帖**：「每日推歌」排版（封面 / 歌名 / 歌手 / 专辑 / 曲风，文字全可改），开启后才显示设置；退场时封面和歌名丝滑平移到正片位置，不跳、不重叠。可选片头带不带音频，片头图就是导出视频的封面。
- **歌词对不齐能修**：逐句微调、波形 / AI 自动 / 点按对齐、逐字打点（tap sync）；Enhanced LRC 逐字导入导出、SRT 导出，翻译自动查找、找不到机翻。
- **社区**：聊天室 + 讨论，聊模板和灵感。

### ⌨️ 导出与音频

- **导出不打折**：预览和导出同一套渲染，实时渲染什么样导出什么样——不降画质、不丢动画。2K 60fps 离线逐帧、硬件编码、多段并行绘制加速。
- **频谱是真的**：离线 FFT 预计算频段 / 节拍 / onset / BPM，频谱和背景效果跟着这首歌的真实数据跳，不是估算的假包络。
- **响度对齐平台**：原音量 / -23 / -16 / -14 / -11 LUFS 五档，发到哪个平台都不忽大忽小；导出音频 320kbps 起、源音质不降。
- **先听最响 10 秒**：一键定位副歌段快速预览，不用整首拖进度条；导出前自动预检字体缺字 / 空间 / 歌词异常，免得导完才发现坏了。
- **整张歌单一起导**：批量套模板导出，单首失败自动跳过，可随时取消。

---

## 🎯 工作原理

1. **听**：先离线解码整首歌，把每帧的频段、节拍、onset 与 BPM 算好存表，渲染时只读表，所以预览和导出算出来一模一样。
2. **画**：Kotlin 原生 Canvas + AGSL shader 逐帧画背景、封面、歌词与频谱；预览和导出共用同一 `drawFrame`，动画只由帧时间决定，分段并行也不会冻结或跳切。
3. **出**：MediaCodec 硬件编码 H.264 MP4，逐帧打时间戳并校验帧数，防静默坏片；音频按选好的响度档与码率混入。

## 🚀 快速开始

### Android（推荐）

[Releases](https://github.com/hands0513/hANDs-dB/releases/latest) 下载 APK 安装，Android 8.0+。更新走应用内检查更新 + 热更新。

### 网页版

直接打开 https://hands0513.github.io/hANDs-dB/ ，或本地打开仓库根目录 `index.html`。

### 从源码构建

需要 JDK 17 + Android SDK 34，自备签名、Whisper 模型与 ONNX 库：

```bash
bash native/build.sh
```

---

## 🔌 支持的 AI 服务

AI 是可选增强，不填 Key 也能用：全部降级本地规则，搜歌、生成、导出照常。填了 Key，封面理解、文案和 shader 生成才走模型。

| 服务 | 用途 | 说明 |
| --- | --- | --- |
| **智谱 AI** | GLM-4.6V-Flash 看封面、GLM-4.7-Flash 总结统筹、CogView-3-Flash 生图、CogVideoX-Flash 图生视频 | 用户自备 Key，本机加密存储，不内嵌、不走后端 |
| **硅基流动 / 百炼等** | 备用 Key 槽 | OpenAI 兼容接口 |
| **Pollinations** | AI 文案 | 免费接口，或自备 OpenAI 兼容接口 |
| **Whisper（本地）** | 离线歌词对齐 | tiny 内置，base / small 按需下载，ONNX Runtime，音频不上传 |

AI 生成的 shader 会先实编译自检，错误带行号回喂模型修正（最多 3 轮）。

## ⚠️ 已知限制

- 桌面 / 网页版停在旧版本，功能以 Android 版为准。
- 歌词自动对齐是起点不是终点，导出前建议听一遍；对不齐的地方逐字打点手动修。
- 长视频高分辨率导出吃性能与发热，分段并行会自动限段，个别机型并发编码器不足时回退单段（慢但不失败）。
- 歌词、封面、音频版权归原权利方，发布前自行确认授权。

## 🔮 后续方向

- 导出继续提速（GL 直绘编码器方向），不损画质与动画。
- 模板与背景效果持续热更新扩充。
- 桌面版跟进 Android 功能。

## 📋 环境要求

- **运行**：Android 8.0+（arm64），导出 2K 60fps 建议中高端机型。
- **构建**：JDK 17、Android SDK 34。
- **网络**：搜索、链接解析、热更新与可选 AI 服务需要联网；本地文件生成与导出可离线。

## 🛠️ 开发

```bash
# Android 打包（产物 distinct filename，同签名覆盖安装）
OUT=~/hANDs-dB-check.apk bash native/build.sh
```

约定：新功能默认非线性原地动画、不全屏刷新；每版同步 GitHub 并写 Release 说明；热更新只下发内容 / 配置 / 模板 / shader，代码走安装包。

## 📚 调用与参考

### 调用的服务 / 接口

- **智谱 AI**（用户自备 Key、本机加密存储、不内嵌）：GLM-4.6V-Flash 看封面、GLM-4.7-Flash 深度思考总结与统筹、CogView-3-Flash 生图、CogVideoX-Flash 图生视频；也支持硅基流动 / 百炼等备用 Key 槽。没填 Key 时全部降级本地规则。
- **音乐平台公开链接**：网易云 / QQ / Spotify / Apple / YouTube 链接解析封面、同步歌词与翻译。Spotify 走官方 OAuth PKCE（自备 Client ID），网易云不扫码、不收 cookie。
- **歌词与元数据**：Meting、LRCLIB、iTunes Search、Spotify / YouTube oEmbed。
- **离线对齐**：Whisper（tiny 内置，base / small 按需下载）+ ONNX Runtime，音频不上传。
- **AI 文案**：Pollinations 免费接口，或自备 OpenAI 兼容接口。
- **素材**：Wikimedia Commons / Openverse 等 CC0 / 公有领域真实图片。
- **社区与热更新**：自建社区后端 + GitHub Pages / jsDelivr 镜像下发 `hotupdate.json`（模板参数、背景效果、公告、UI 配置）。

### 参考的项目 / 思路

借鉴思路与操作逻辑，不抄代码、图标与素材：

- **ClipWeaver**（MIT）：音频特征预计算、预览导出同渲染器、AI shader 编译自检闭环、母带响度、批量导出。
- **Glitchframe**（MIT）：逐字时间轴编辑、10 秒最响段预览、效果与背景分类思路。
- **Phrasync**（Apache-2.0）：tap sync 逐字对齐、Enhanced LRC、导出预检与字体缺字检查。
- **MeloX-Android**（GPL-3.0）：只学 UI 操作逻辑——预览跟手展开/收回、底栏液态玻璃透镜、歌词逐字点亮与焦点缩放、列表滑动操作；代码未复用。
- **Remotion**：程序化逐帧渲染视频的思路（本项目为 Kotlin 原生 + MediaCodec 离线逐帧导出）。
- **220 个动画 / shader 仓库调研**：背景效果的原理参考，效果全部自研实现（AGSL RuntimeShader + Canvas 降级），GPL / AGPL / 非商用项目只借原理。
- **歌词视频类产品**：Kirakara、MiliKara、LyricCinema、L1MV、Folia、Versecraft、coverbeat——版式与交互灵感，区别是本项目链接驱动。
- **美感规则**：提炼自 Hallmark、UI UX Pro Max、Minimalist UI、UI System Discipline 等 skill，喂给 AI 统筹与质检。

## 📜 更新日志

完整说明见各 [Release](https://github.com/hands0513/hANDs-dB/releases)。最近几版：

- **0.1.6.3**：16 个跨界新模板（报纸头版 / 剧本页 / LED广告牌 / 手写笔记本 / 聊天记录 / 代码编辑器 / 热敏小票 / 搜索骨架屏 / 像素舞台 / 黑色漫画格 / 赛璐璐天空 / 棱镜隧道 / 驻波声纹 / 双行扫光 / 重音大字 / 反馈拖尾，每款 4 变体）；片头平移量化全自动适应新模板，不再逐模板调参。
- **0.1.6.2**：背景只剩一条「使用中」、默认黑白灰、底栏隐藏后点一下才恢复、搜索排在链接生成上面。
- **0.1.6.1**：片头封面阴影改软阴影并与正片衔接对齐、新桌面图标（纯黑底音符声波 + 一点红）、弹出栏不挡预览、状态栏适配、歌词滚动导出修复、导出多核并行加速。
- **0.1.6**：四栏瘦身、拇指导出弹出、背景/片头弹出、搜索合并、真实频谱 BPM、64 新效果、Shader 六模板、片头独立框架平移、导出动画修复、黑白灰默认、退出停播。
- **0.1.5.27**：MeloX UI 操作逻辑四项、底栏透镜修复、片头背景同步。
- **0.1.5.26**：搜索下载上线。

## 📄 许可

仓库未附开源许可证文件，代码版权归作者所有；参考项目各自的许可证见上。歌词、封面、音频版权归原权利方，发布前自行确认授权。
