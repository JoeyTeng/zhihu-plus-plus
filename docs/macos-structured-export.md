# macOS 正文 JSON 导出

打开一条回答或一篇专栏文章，等正文加载完成后，点正文顶栏右侧的「导出为 JSON」，选择要保存的文件。导出使用当前正在阅读的内容。

JSON 的 `version` 为 `1`，包含 `source_url`、`title`、`author`、`published_at`、`updated_at`、`body_html` 和 `images`。`source_url` 是由实际加载的内容 ID 组成的知乎原链接。时间使用 ISO 8601，未知的时间或作者用 `null` 表示。正文保留 HTML 和其中的图片引用。当前版本的 `images` 为空对象，图片文件可以由下游工具另外提供。

可以用 `./gradlew :macosApp:packageDebugMacosApp` 构建本地试用版。产物在 `macosApp/build/bin/macosArm64/debugApp/Zhihu++.app`。

## 无界面命令行导出

macOS 导出按钮和 `zhihu` 命令共用 `zhihu-core`。命令行只需要 JDK 17，可单独构建和运行。

```sh
./gradlew -p zhihu-tools :zhihu-cli:installDist
zhihu-tools/zhihu-cli/build/install/zhihu/bin/zhihu export \
  --input detail.json \
  --url https://www.zhihu.com/question/123/answer/456 \
  --output document.json
```

`--input` 接受已有的 v1 导出文件，或已取得的结构化详情。

```json
{
  "source": {"kind": "answer", "question_id": 123, "answer_id": 456},
  "title": "Example answer",
  "author": "Example author",
  "published_at_epoch_seconds": 1735689600,
  "body_html": "<p>Example body</p>"
}
```

专栏详情的 `source` 使用 `{"kind": "article", "article_id": 123}`。作者、两个时间字段和图片字节可省略。图片内嵌时，`images` 用原始图片地址作为键，文件字节的 Base64 编码作为值。

`--input -` 从标准输入读取，`--output -` 或省略该参数时把 v1 JSON 写到标准输出。`--url` 用于核对文档属于指定回答或专栏。输入和输出各限 64 MiB。Downloader 可以把输出交给现有 PDF 工具。全文取得及登录仍由上游数据源负责。
