# CloudVinyl · 云胶唱片

<!-- github:start -->
[![CloudVinyl 1.0.3](docs/badges/release.svg)](https://github.com/csforganization/cloudvinyl/releases/tag/v1.0.3%2Bmc26.2) ![Minecraft Java 26.2](docs/badges/minecraft.svg) ![Fabric Loader 0.19.3+](docs/badges/loader.svg) ![Java 25+](docs/badges/java.svg)
<!-- github:end -->

把喜欢的网易云音乐刻成一张唱片，放进 Minecraft 的原版唱片机。朋友走进店里，听到的正是你在听的那一段。想给整座大厅放音乐，也可以用一张唱片控制多台唱片机。

<!-- github:start -->
**[下载客户端](https://github.com/csforganization/cloudvinyl/releases/download/v1.0.3%2Bmc26.2/CloudVinyl-Client-1.0.3%2Bmc26.2.jar)**　·　**[下载专用服务端](https://github.com/csforganization/cloudvinyl/releases/download/v1.0.3%2Bmc26.2/CloudVinyl-Server-1.0.3%2Bmc26.2.jar)**　·　[双端安装包与离线手册](https://github.com/csforganization/cloudvinyl/releases/download/v1.0.3%2Bmc26.2/CloudVinyl-1.0.3%2Bmc26.2-install.zip)
<!-- github:end -->

![两台原版唱片机正在播放，中央是云胶唱片的刻录机](docs/images/record-shop.png)

## 我该装哪一份？

需要 **Minecraft Java 版 26.2**、**Java 25+**、**Fabric Loader 0.19.3+** 和适配 26.2 的 **Fabric API**。每个实例的 `mods/` 里只放一份云胶唱片。

| 使用场景 | 放进 `mods/` 的文件 |
| --- | --- |
| 单人游戏、局域网房主、加入服务器的每位玩家 | `CloudVinyl-Client-1.0.3+mc26.2.jar` |
| 独立运行的多人服务器 | `CloudVinyl-Server-1.0.3+mc26.2.jar` |

客户端已包含单人和局域网所需的逻辑。升级时先备份存档，退出游戏并保存停服，替换两端旧包。原配置、已发出的唱片和任务文件都可以保留。

## 放第一首歌

**服主试播**　用 OP 等级 2 及以上的角色输入 `/cloudvinyl`，或点物品栏里的小唱片。搜索歌名、粘贴歌曲 ID 或网易云分享链接，选一首标有「可完整播放」的歌，点「领取典藏唱片」，手持唱片右键原版唱片机。

**生存刻录**　请服主先在「管理设置」里开启空白唱片和刻录机的合成。放好刻录机后，按这三步操作。

1. 潜行右键刻录机，从榜单、歌单或搜索结果里选歌。双击可以试听，选好后点「绑定到刻录机」。
2. 关掉面板，手持一张空白唱片右键刻录机。唱盘会转动 **5–15 秒**。
3. 绿灯亮起后再右键一次，从机顶拾取标准版唱片。机器会记住这首歌，下一张可以直接刻。

![在 OP 面板查看收藏。底栏正在试听《松林夜航》，右侧可将选中的《琥珀车站》做成唱片](docs/screenshots/browse-playing.png)

试听只有自己听见，其他游戏声音会暂时静音。收藏和历史按账号保存在本机，刻录机和 OP 面板都能打开。各玩家的客户端独立获取平台授权的音频，服务器只保存曲目信息和播放状态。无需自建音乐服务，能否完整播放取决于各自的网络和平台授权。

## 给大厅布置一组唱片机

把一台唱片机放在吧台，其他的挂在天花板上。分好组以后，在吧台放入或取出一张唱片，就能让全厅的音乐一起响起或停下。

- **调谐台**　准备同一首歌的 **2–32 张**唱片，潜行右键逐张放入。双手留空，正常右键开始调谐，等 15–30 秒再右键一次取回整组。第一张会带上[主控金冠](docs/screenshots/station-master-item.png)。
- **一起播放**　把跟随唱片留在天花板上的唱片机里，它们会等待主控。在吧台插入主控，全组一起播。中途加入的唱片自动跟上，取出主控全组就停。旧频道重新调谐后也能指定主控。
- **铭刻台**　手持唱片右键可绑定给自己，潜行右键还会开启循环。要全厅循环，只需给主控开启。绑定后仅本人或 OP 能取碟，拆唱片机前必须先取出唱片。

两台设备默认只接收典藏版，服主可分别允许标准版使用。每台唱片机的收听范围是 **64 格**，单个客户端最多同时播放 **7 个**世界唱片机声源。

典藏版会根据墙体、门洞、水面和房间大小改变听感。按 **F3 + 8** 可[查看声音的传播路径](docs/screenshots/tuned-hall.png)。路径追踪在电脑上默认开启，手机上默认关闭。定向音频、隐藏式字幕和唱片音量沿用游戏设置。

## 服主常用设置

新世界的自然曲库和典藏列表都是空的。空白唱片、刻录机、铭刻台和调谐台的合成也默认关闭，每项可以单独改配方和开关。

| 想做什么 | 在管理面板里怎么做 |
| --- | --- |
| 让玩家探索时找到标准版 | 点「加入自然曲库」，再设置宝箱、苦力怕掉落和图书管理员交易的概率 |
| 限制玩家刻录曲目 | 在「管理设置」编辑黑白名单，或关闭玩家刻录 |
| 在创造栏、JEI 和任务奖励里显示典藏版 | 点「加入典藏列表」。只领取到背包不会上架 |
| 给某首歌单独设置合成 | 在典藏列表打开「配方」，排好九宫格后点「保存并启用」 |

用 `/cloudvinyl give <玩家> <歌曲ID>` 可直接发一张典藏版。手改 `config/cloudvinyl/server.json` 后，用 `/cloudvinyl reload` 重读。管理面板快捷键默认未绑定，可在「选项 → 控制 → 按键绑定 → 云胶唱片」设置。

可选联动包括 Mod Menu 的个人设置、Jade 的设备状态、JEI 的物品和配方、FTB Quests 的「云胶典藏」奖励分类，以及 ZstdNet 的连接统计。使用 FTB 时请一并安装 FTB Library 等相应依赖。

## 文档与开发

- [安装、配方与排错](docs/安装与管理.md) · [服务端默认配置](docs/examples/server.defaults.json) · [客户端默认配置](docs/examples/client.defaults.json)
- [FTB Quests 奖励教程](docs/FTB任务奖励.md) · [奖励示例](docs/examples/ftb-collector.json5)
- [实机截图](docs/实机截图.md) · [兼容性与测试报告](docs/测试报告.md) · [构建、测试和资源来源](docs/开发与测试.md)

<!-- github:start -->
完整解压安装包，用浏览器打开 `docs/index.html`，可以离线看图文手册、试听不同房间和墙体的效果。
<!-- github:end -->

试听样本使用合成信号，发行包不含歌曲录音。

使用 JDK 25 在项目根目录运行 `./gradlew build`，Windows 使用 `gradlew.bat build`。正式 JAR 分别生成在 `client/build/libs/` 和 `server/build/libs/`。完整运行音频测试还需要 FFmpeg。

客户端使用 JLayer、JAAD 和 jFLAC 解码。声学材质表改编自 USS_Shenzhou 的 Channel，保留原数值，原作者对修改版不提供保证。来源、许可与附加条款见客户端 JAR 内的 `META-INF/licenses/cloudvinyl/`。
