# macOS 正文 JSON 导出

打开一条回答或一篇专栏文章，等正文加载完成后，点正文顶栏右侧的「导出为 JSON」，选择要保存的文件。导出使用当前正在阅读的内容。

JSON 的 `version` 为 `1`，包含 `source_url`、`title`、`author`、`published_at`、`updated_at`、`body_html` 和 `images`。可用时也会包含作者主页 `author_url` 和回答所属的问题链接 `question_url`。`source_url` 是由实际加载的内容 ID 组成的知乎原链接。时间使用 ISO 8601，未知的时间或作者用 `null` 表示。正文保留 HTML 和其中的图片引用。通过窗口按钮保存时，`images` 为空对象。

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

## 本机链接读取接口

给 macOS 应用设置 `ZHIHU_EXPORT_TOKEN_FILE` 后，它会在 `127.0.0.1:18765` 提供导出服务。`ZHIHU_EXPORT_PORT` 可指定另一端口。令牌文件应由当前用户拥有，权限为 `0600`，内容为 32 个随机字节的小写十六进制编码。

```sh
install -d -m 700 "$HOME/.config/zhihu-local"
token_file="$HOME/.config/zhihu-local/token"
(umask 077; set -C; openssl rand -hex 32 > "$token_file")
ZHIHU_EXPORT_TOKEN_FILE="$token_file" /path/to/Zhihu++.app/Contents/MacOS/ZhihuPlusPlus
```

使用正常登录的知乎++ 账号接收请求。HTTP 客户端向 `POST /v1/resolve` 发送 Bearer 令牌与 JSON `{"url":"https://www.zhihu.com/question/123/answer/456"}`。服务校验链接对应的实际内容，成功后返回 v1 JSON。回答和专栏正文使用原始 HTML，`images` 随响应带上取得的知乎配图字节。账号凭据只用于同源 HTTPS 请求。部分图片不可用、超时或超过大小限制时保留原始引用，排版端会标出缺图。登录失效、访问受限或限流会返回相应错误。

Downloader 应配置同一个令牌文件与端口，并把成功响应交给离线 PDF 排版流程。应用退出后，接口随进程关闭。
