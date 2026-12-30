# hANDs#dB — 歌词视频生成器

**粘贴歌曲链接，一键做歌词视频。**

支持网易云 QQ Spotify Apple YouTube。自动拿高清封面、同步歌词、中文翻译；上传本地音频对齐后，导出 2K 60fps 歌词视频，还顺带封面图和标题文案。

![桌面版](docs/desktop-ui.svg)

| Android | Windows | 网页 |
|---|---|---|
| APK 直接装 | 便携包解压双击，免装 Java / ffmpeg | 打开 `index.html` |
| 生成 / 歌单 / 封面 / AI MV / 设置 | 同功能，键鼠快捷键拖拽 | 单文件 |

> 音频只能上传本地文件。不解析、不下载任何平台音频，不收集账号密码 cookie。

## 下载

到 [Releases](https://github.com/hands0513/hANDs-dB/releases) 下载最新版 **0.1.0**：

- **Android**：`hANDs-dB-v0.1.0.apk`（46 MB，Android 8.0+）
- **Windows 推荐**：`hANDs-dB-desktop-v0.1.0-portable.zip`（约 85 MB，内置 JRE 17 + ffmpeg，解压双击 exe）
- Windows 单文件 exe / jar 也在 Release 里，但需要自备 Java 17+ 和 ffmpeg。

未签名，Windows SmartScreen 拦截时选「更多信息 → 仍要运行」。

## 怎么用

1. **生成**：粘贴歌曲链接，点生成。封面、歌词、翻译自动来。也可以搜「歌名 歌手」，从全部候选里选。
2. **传音频**：上传本地音频，自动对齐歌词。不准就 AI 对齐、波形、点按、微调。
3. **选样子**：版式里选模板、字体、画幅，开关翻译 / 频谱 / 逐字。
4. **导出**：选画质、帧率、码率。默认 **2K 60fps、主流码率、音频 320k**。
5. **发出去**：封面页保存封面图，复制标题、简介、标签。

## 功能

### 歌词视频
- 高清封面：网易云 2000px、QQ 1200px、Apple 3000px。前景封面不模糊，背景封面融化。
- 同步歌词 + 中文翻译，官方译文优先；逐字卡拉 OK、频谱、平滑滚动。
- 歌词对齐：时长校正 + 波形 + Whisper tiny 离线 AI，音频不上传。
- 导出：720p / 1080p / 2K / 4K，30 / 60fps；视频码率流畅 / **主流** / 高 / 极致，音频 192k / 256k / **320k**。离线逐帧生成，不是录屏。
- 画幅 16:9 / 9:16 / 1:1。

### 模板（26 套，分类选）
经典大封面（默认）、黑胶、居中；Folia 灵感 9 套；Apple Music；动态排版（巨字、打字机、霓虹、Brat、文字墙、备忘录、代码雨、粉笔、蜡笔）；黑胶频谱、频谱环、播放器卡、Canvas 循环。

字体按中文 / English / 日本語 / 한국어 分类，二级滚动选择，不平铺。

### AI MV（独立底栏）
操作和生成页一样，只做 MV。

- **只选真实素材，绝不生成图片。** AI 只按歌词和曲风写搜索关键词，素材来自 Wikimedia Commons / Openverse 真实图片视频，仅 CC0 / 公有领域 / CC BY，署名可复制。
- 风格：夜景霓虹、海边日落、雨天街道、山野公路、复古胶片、黑白极简、森林晨雾、城市天台，也可自定义。
- AI 指令窗口只认 MV 制作指令：换素材、夜景风格、字幕大一点、横屏、导出。
- 可接入自己的 AI API（OpenAI 兼容），只做分析和文案；不填就用免费接口。

### 歌单
粘贴网易云 / QQ / Spotify 公开歌单，点一首直接生成。Spotify 可官方授权登录读自己的歌单（自备 Client ID，Redirect URI `handsdb://spotify-callback`）。网易云无个人 OAuth，不扫码、不收 cookie，公开歌单链接导入。

### 封面与文案
封面只放一句歌词 + 翻译 + 歌名 + 歌手。文案每次一套：一个标题、两段简介（第一段曲风介绍，第二段歌词故事）、一行标签。换一批换一套。

### 界面
纯黑扁平、深灰大圆角、白字粗图标。所有切换非线性原地动画，不全屏刷新。折叠栏默认只开歌曲，开一栏关其他（设置可关）。键盘弹起底栏不被顶起。预览进度条点按显示、拖动 seek。设置持久保存。

## 桌面版

![桌面版界面](docs/desktop-ui.svg)

和 Android 同步发布，界面按电脑习惯：菜单栏、Ctrl+O 打开音频、Ctrl+E 导出、Ctrl+L 链接框、空格播放、←/→ 快退快进、拖放音频歌词封面、滚轮 seek、右键菜单。

便携包免装 Java / ffmpeg。桌面暂无 Whisper 对齐和 Spotify 登录，模板为子集（经典 / 黑胶 / 居中 / Apple Music / AI MV）。

## FAQ

**为什么要上传音频？**
链接只拿封面歌词翻译。音频版权和平台规则决定了只能用你自己的本地文件。

**没音频能预览吗？**
能，歌词照常滚动。导出带声音需要音频。

**AI MV 是生成的图吗？**
不是。全部真实素材，AI 只选材。来源和署名在导出栏可复制。

**自己的 AI API 怎么接？**
设置 → AI 接口，填 Base URL / 模型 / Key。Key 加密存本机，只做文本分析文案。

**导出黑屏 / 时长不对？**
0.0.8 已修时间戳。还遇到就降到 1080p 再试，并反馈机型和规格。

**文件太大？**
2K60 主流码率约 26 Mbps。降画质或选流畅码率。

**Spotify 登录要什么？**
[developer.spotify.com](https://developer.spotify.com) 建应用，Redirect URI 填 `handsdb://spotify-callback`，Client ID 填进歌单页。不配也能用公开链接。

## 默认值

| 项目 | 默认 |
|---|---|
| 模板 | 经典大封面 |
| 导出 | 2K 60fps，横屏 16:9 |
| 码率 | 视频主流，音频 320k |
| 画面 | 翻译 + 频谱 + 逐字开，其余关 |
| 水印 | `@hANDs_dB`，钩子空白 |
| 外观 | 纯黑深色 |

## 技术与来源

链接解析 Meting / LRCLIB / iTunes / Spotify oEmbed + OAuth PKCE / YouTube oEmbed；翻译官方优先；AI 文案 Pollinations 免费接口或自备 OpenAI 兼容接口；AI MV 素材 Wikimedia Commons / Openverse；对齐 Whisper tiny + ONNX Runtime 离线；Android MediaCodec 逐帧导出，桌面 ffmpeg 管道导出。界面 Kotlin 原生 Views / Swing，零第三方 UI 依赖。

借鉴思路不抄代码：Kirakara、MiliKara、LyricCinema、L1MV、Folia、Versecraft、coverbeat。区别是链接驱动：一条链接备齐封面歌词翻译封面文案。

## 构建

```bash
# Android（JDK 17 + Android SDK 34，自备签名/模型/ONNX）
bash native/build.sh
# 桌面（JDK 17 + kotlinc）
bash desktop/build.sh
```

网页版直接打开 `index.html`。

## 更新日志

### 0.1.0
导出规格切换原地动画不刷新；桌面版首发 + Windows 便携包免装；模板 0–25 全列出；AI MV 独立底栏真实素材；自定义 AI API；文案带曲风介绍；搜索全部候选二级选择（小封面 + 歌手_《专辑》）；音频显示文件名可移除；链接框介绍「支持网易云 QQ Spotify Apple YouTube」。

### 0.0.9
前景封面去光泽拉高清；画质帧率码率移导出栏；链接清空；折叠互斥默认只开歌曲。

### 0.0.8
修导出黑屏、时长十几小时、没声音（时间戳归零 + GLES 喂帧）。

### 0.0.7
模板字体二级选择不闪；键盘底栏不动；真扁平；预览进度条；60fps 预览；多语言字体真生效；热门模板；设置瘦身。

### 0.0.6
去网易云登录；扁平设计；模板分类；字体选择；导出并行提速不降码率；音频不降质。

更早版本见 Release 说明。

---

歌词、封面、音频版权归原权利方，发布前自行确认授权。
