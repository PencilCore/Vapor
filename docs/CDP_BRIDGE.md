# Vapor 内置浏览器：页面级重构与外部 CDP 桥

## 1. 内部驱动层（page-scoped agent bridge 设计）

| 通用概念 | Vapor 实现 |
| --- | --- |
| 每页稳定身份 / generation / owner | `BrowserTab.id` + `PageBridge.generation`；主文档开始加载、WebView 回收、渲染进程重建时分代次 +1 |
| Agent bridge 按页面排队 | `PageBridge.queue`（每页一把 `Mutex`）；`browser_*` 工具与外部 CDP 命令在**同一页**排队，不同页互不阻塞（替代原来整个会话一把 `aiMutex`） |
| Snapshot + delta 观察模型 | `PageObservationStore`：同一文档内元素编号稳定（`data-vapor-idx` + `window.__vaporRefNext` 单调递增、不复用），`browser_snapshot(delta=true)` 只返回新增 / 变化 / 消失的编号 |
| 引用作用域校验 | `checkRef(pageId, generation, ref)`：未观察 / 文档已变更（代次不符）/ 编号不存在时直接拒绝，要求重新 `browser_snapshot` |
| 权限 / 策略边界 | `PagePolicy`：智能体导航只允许 http/https；智能体操作期间拦下 `intent:` / `javascript:` / `file:` 等跳转（不唤起外部 App，并在结果里说明）；cookie 仅当前 origin 作用域；不允许清空全部 cookie / 拉起文件选择器 |

关键文件：

- `vapor-browser-bridge/src/main/kotlin/com/pencilcore/vapor/bridge/PagePolicy.kt`
- `vapor-browser-bridge/src/main/kotlin/com/pencilcore/vapor/bridge/PageObservationStore.kt`
- `app/src/main/java/studio/unl/vapor/workspace/BrowserPageBridge.kt`
- `app/src/main/java/studio/unl/vapor/workspace/WorkspaceSessions.kt`（`BrowserSession`）

**双指缩放与模型的隔离**：浏览器 WebView 开启内置缩放（`supportZoom` / `builtInZoomControls`，不显示缩放按钮），用户双指捏合只影响肉眼查看。每次智能体驱动（`browser_*` 工具 / 外部 CDP）前，`prepareTab` 调 `resetZoomForAgent`：用 `innerWidth / visualViewport.width` 读相对缩放倍率（默认比例下恒为 1，电脑版页面适配宽度或视口冻结改尺寸也不会误判成用户缩放），算出 `browserZoomResetFactor` 后用 `WebView.zoomBy` 复位回默认比例并等可视视口回到布局视口（最多 600ms）——模型与 CDP 的截图、快照、视口比例坐标始终基于未缩放的布局视口；「点选页面元素」发送给模型时按 `window.visualViewport` 的宽高与偏移换算（`buildPickElementScript`），缩放状态下点哪拾取哪。

## 2. 外部 CDP 桥（自建 WebSocket 服务器，跑在 App 进程内）

`vapor-browser-bridge` 里的 `VaporCdpServer` 用 `java.net.ServerSocket` 手写 RFC6455 WebSocket + HTTP 服务发现，**只监听 `127.0.0.1`**，所有请求都需要 token。

### 2.1 发现端口与 token

App 启动后（`ChatViewModel.init` → `BrowserCdpRuntime.start()`）：

```bash
adb logcat -s VaporCdp
# I VaporCdp: CDP bridge listening: http://127.0.0.1:9333/json/version?token=<24位随机串>
```

端口优先 9333，被占用时顺延（最多 12 个）。token 每个进程随机生成，只打印在 logcat（普通 App 无权限读取）。

### 2.2 端点

- `GET /json/version?token=...` → 浏览器版本 + `webSocketDebuggerUrl`
- `GET /json/list?token=...` → 当前活跃会话里每个标签页一个 page target：
  `{id: "<convKey>.tab-<tabId>", type: "page", title, url, webSocketDebuggerUrl: "ws://127.0.0.1:<port>/devtools/page/<convKey>.tab-<tabId>?token=..."}`
  （page id 带会话 key，不同会话的同号标签不会撞车；切走会话后旧 page id 的 dispatch 会被拒绝，不会串到新会话的浏览器）
- `ws://127.0.0.1:<port>/devtools/page/<pageId>?token=...` → 单页面作用域的 CDP 子集（消息不需要 sessionId）
- `ws://127.0.0.1:<port>/devtools/browser?token=...` → 浏览器级 `Target` 域 + 扁平会话（支持 `Target.getTargets` / `attachToTarget` / `setAutoAttach` / `setDiscoverTargets` / `detachFromTarget`，带 `sessionId` 的消息路由到对应页面）

鉴权也支持 `X-Vapor-Token: <token>` 头或 `Authorization: Bearer <token>`。

### 2.3 已实现的 CDP 方法（页面级）

- `Page.enable` / `Page.disable` / `Page.reload` / `Page.navigate` / `Page.getNavigationHistory` / `Page.getFrameTree` / `Page.getLayoutMetrics` / `Page.bringToFront` / `Page.captureScreenshot`（`format=jpeg|png`、`quality`）
- `Runtime.enable` / `Runtime.disable` / `Runtime.evaluate`（`expression`、`returnByValue`）
- `Input.dispatchTouchEvent`（`touchStart`/`touchMove`/`touchEnd`/`touchCancel`，坐标按 CSS 像素 × density 换算）、`Input.dispatchMouseEvent`（`mousePressed`/`mouseMoved`/`mouseReleased`）、`Input.insertText`
- `Page` 事件：`Page.frameStartedLoading`、`Page.frameNavigated`、`Page.loadEventFired`
- 占位成功（无实际效果）：`Network.*`、`Log.*`、`DOM.enable`、`CSS.enable`、`Emulation.setFocusEmulationEnabled`、`Emulation.setDeviceMetricsOverride`、`Page.setLifecycleEventsEnabled`

未实现的方法返回 JSON-RPC 错误 `-32601`。

### 2.4 一个最小调用示例（Python，需 `pip install websockets`）

```python
import asyncio, json, websockets

async def main():
    token = "替换为 logcat 里的 token"
    async with websockets.connect(f"ws://127.0.0.1:9333/devtools/page/<convKey>.tab-1?token={token}") as ws:
        async def call(i, method, params=None):
            await ws.send(json.dumps({"id": i, "method": method, "params": params or {}}))
            while True:
                msg = json.loads(await ws.recv())
                if msg.get("id") == i:
                    return msg
        print(await call(1, "Page.navigate", {"url": "https://example.com"}))
        await asyncio.sleep(1.5)
        print(await call(2, "Runtime.evaluate", {"expression": "document.title", "returnByValue": True}))
        shot = await call(3, "Page.captureScreenshot", {"format": "png"})
        open("shot.png", "wb").write(__import__("base64").b64decode(shot["result"]["data"]))

asyncio.run(main())
```

真机使用需要先做端口转发：

```bash
adb forward tcp:9333 tcp:9333
```

### 2.5 与 Playwright 的兼容性（重要）

- `VaporCdpServer` 实现的是 **CDP 常用子集**，不是完整 CDP；桌面 Chromium 环境里的桥接工具能用，是因为底层有真实 CDP 代理。Android WebView 没有能被 App 内直连的标准 CDP 端口，因此 **不保证 Playwright `connectOverCDP()` 的全量 handshake 可用**（例如 `Runtime.callFunctionOn`、`DOM.*`、独立 isolated world、`Runtime.executionContextCreated` 事件等未实现）。
- 备用路径：`BrowserCdpRuntime` 已调用 `WebView.setWebContentsDebuggingEnabled(true)`。对已开启 WebView 调试的机器可以：
  ```bash
  PID=$(adb shell pidof -s studio.unl.vapor)
  adb forward tcp:9222 localabstract:webview_devtools_remote_$PID
  ```
  然后让桌面 CDP 客户端连接 `http://127.0.0.1:9222`（这是真实的 Chromium DevTools 协议，但 Android WebView 对多目标 / 多 profile 的语义与桌面 Chromium 不完全一致，Playwright 是否可用需以实际版本实测为准）。

## 3. 测试

- `:vapor-browser-bridge:test`：策略白名单 / cookie origin 作用域、观察增量与引用失效、WebSocket 握手 / HTTP 发现 / 页面与浏览器扁平会话路由 / 事件分发 / 鉴权。
- `:app:testDebugUnitTest`、`:app:assembleDebug`：App 侧编译与回归。