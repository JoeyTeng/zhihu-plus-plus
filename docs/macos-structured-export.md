# macOS 正文 JSON 导出

打开一条回答或一篇专栏文章，等正文加载完成后，点正文顶栏右侧的「导出为 JSON」，选择要保存的文件。导出使用当前正在阅读的内容。

JSON 的 `version` 为 `1`，包含 `source_url`、`title`、`author`、`published_at`、`updated_at`、`body_html` 和 `images`。`source_url` 是由实际加载的内容 ID 组成的知乎原链接。时间使用 ISO 8601，未知的时间或作者用 `null` 表示。正文保留 HTML 和其中的图片引用。当前版本的 `images` 为空对象，图片文件可以由下游工具另外提供。

可以用 `./gradlew :macosApp:packageDebugMacosApp` 构建本地试用版。产物在 `macosApp/build/bin/macosArm64/debugApp/Zhihu++.app`。
