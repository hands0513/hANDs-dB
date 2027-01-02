# Third-Party Licenses / 第三方来源登记

hANDs#dB 模板库部分模板的版式与绘制逻辑移植/适配自以下开源项目。
移植代码位于 `native/app/src/main/java/com/hands/db/Render.kt` 的
Top8 模板族（模板 ID 44–62），为 Kotlin Canvas 适配实现。
本项目源码公开于 GitHub；GPL/AGPL 义务（保留声明、源码公开、
衍生同许可证）据此履行。若将来做闭源版本，须先剥离 GPL/AGPL 部分。

| 模板 ID | 模板 | 来源仓库 | 许可证 | 移植内容 |
|---|---|---|---|---|
| 44 | 流体歌词 | https://github.com/amll-dev/applemusic-like-lyrics | AGPL-3.0 | 封面取色流体背景、逐词扫光歌词版式 |
| 45–48 | 已发送 / 瑞士拼贴 / 暗房显影 / 拼豆工坊 | https://github.com/woshi32s/liziair | AGPL-3.0 | 舞台版式与视觉机制 |
| 49–51 | 报纸 / 小票 / 备忘录2 | https://github.com/abdullohazis/inimotion-lyrics | MIT | Found Lyrics 文本世界机制（荧光笔划句、逐行打印、高亮行） |
| 52–56 | Retro Fit/Flat/Adaptive/Tiny/Peek | https://github.com/RetroMusicPlayer/RetroMusicPlayer | GPL-3.0 | Now Playing 五版式 |
| 57–59 | 点阵环 / 线条环 / 环柱 | https://github.com/jschm42/clipweaver | MIT | 环形频谱绘制逻辑（dots/lines/bars） |
| 60 | 波形脊柱 | https://github.com/katspaugh/wavesurfer.js | BSD-3-Clause | 全曲波形作进度条的版式与绘制 |
| 61 | 潮汐播放器 | https://github.com/Darkstar085/Sonora | MIT | 进度潮汐 + 格式徽章 HUD 版式 |
| 62 | 桌面窗口 | https://github.com/captbaritone/webamp | MIT | 经典桌面播放器窗口/EQ/列表版式；皮肤为原创绘制，不含 Winamp 商标与素材 |

无许可证项目（如 Immersive、Versecraft）的代码与素材未被搬用。

各许可证全文见对应仓库；MIT/BSD 要求保留的版权声明以本文件
及源码注释形式保留，GPL/AGPL 声明同理。
