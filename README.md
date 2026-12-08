# 轻流下载 · Qingliu

一个基于 aria2 的原生安卓下载器。Android 8+，ARM64。Jetpack Compose / Material 3 界面（浅色 / 深色 / 纯黑，支持壁纸动态取色），无账号、广告、埋点或 WebView。

- 支持 HTTP(S)、磁力和本地 `.torrent` 文件；支持从其他应用分享链接；可一次粘贴多个链接（每行一个）。
- 实时速率与进度、暂停/继续、排队；通知栏显示总进度，下载完成或失败会提醒；失败的任务可一键重试（同目录续传），详情里可复制原始链接。
- 任务详情分为概览 / 分片 / 节点（BT）或连接（HTTP）/ 文件：分片图显示下载进度，节点页显示对端地址、客户端、进度和上下行速度。
- BT 任务默认先暂停，在「文件」页勾选要下载的文件后开始（可在设置关闭）；下载中途也能改选。
- 下载页可一键开启低速模式（上限在设置里选 256K–5M）、全部暂停 / 全部继续，按进行中 / 已暂停 / 失败筛选；排队任务可移到队首或队尾。「已完成」页可清空记录，并显示今日 / 累计流量、峰值与平均速度、完成数和近 7 天下载量。
- 新建下载的「高级选项」可设置文件名、连接数（1–16）、User-Agent、Referer、Cookie、额外请求头和代理。回到应用时若剪贴板里有新的下载链接会提示一键下载（可在设置关闭）。
- 新任务直接保存到「下载/轻流」（Android 11+ 无需权限；Android 8–10 需授予存储权限，未授权时保存在 app 专用目录）。完成后点按即可用系统应用打开，也可另存一份到其他位置。取消未完成的下载会删除已下载部分；移除已完成记录时可选择是否同时删除文件。
- aria2 保留未完成下载的会话和控制文件。Android、厂商省电策略或用户强停可能中断进程；重新打开应用即可让 aria2 尝试从已保存状态恢复。
- 磁力任务默认使用 `https://abcd.520109.xyz` 的 tracker 列表。在「设置」可完全覆盖为其他 HTTPS 订阅地址，或逐行手填 UDP / HTTP(S) tracker；也能手动刷新或恢复默认。首次打开异步拉取，之后可在 Wi-Fi 下后台更新。默认源内置快照兜底；自定义源只用本源缓存，失败不会切回默认。更新只作用于新任务。导入种子保留原有 tracker。公共 tracker 和 BT 对端可能看到实际网络 IP 与任务的 info hash。
- 多线程 HTTP 默认八路（可在高级选项调整）、同时运行最多三个下载。实际带宽取决于网络、服务端、种子和设备。
- 只在回环地址启用带临时密钥的 aria2 JSON-RPC，不对局域网暴露接口。HTTPS 证书校验开启。
- Android 15+ 对后台数据同步前台服务有时长限制。本应用不绕开系统限制。

## CI 安装包

在 **Actions → Android APK → 成功的运行 → Artifacts** 下载 `Qingliu-arm64-debug`。
解压后安装 `Qingliu-arm64-debug.apk`。这是用于试装的调试签名版本，不是 Play 发布包；跨运行的调试签名可能不同。

构建需要 JDK 17、Gradle 8.13、Android SDK 36、NDK r28c（Linux x86_64）与 make、Perl、pkg-config、tar、curl。
```sh
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
bash scripts/build-engine.sh
gradle :app:assembleDebug
```

引擎为 [aria2](https://github.com/aria2/aria2)，TLS 使用 [OpenSSL](https://github.com/openssl/openssl)。
构建产物同时包含相应上游源码压缩包和构建脚本，APK 内附上游许可证。
