# BoxCrew 的只读 MCP 接口

## 游戏内与管理台

0.5.0 起，玩家通过 Fabric 发送投影材料和指令，由专用服使用模型服务商的函数调用接口。玩家无需导出 MCP 文件。服务端按当前授权准备只读快照，允许模型查询材料和可用假人。假人模式还可查询仓储库存与缺料配方。管理台的 Agent 可查询服务器和任务状态。详见 [管理台指南](WEB.md)。

如需让外部开发助手阅读本机模组代码，可通过下方的独立 stdio MCP 服务明确开启。该接口不监听网络端口。游戏内调度和 Web 管理台没有读取本机字节码的工具。

0.6.0 在本地导出及服务端盘点中新增 `packedPreviewOnly`。它只汇总所开容器内潜影盒的已同步物品，不参与散货 `stock` 计算。本地导出后，可通过 `warehouse_state` 的同名 section 分页读取。

## 外部 MCP 客户端

将 BoxCrew 安装在实例的 mods 目录中，保持 Java 25 和 Minecraft 26.1.2 的 Gson 库可用。从仓库根目录使用 PowerShell 7 生成可合并到客户端设置的 JSON。

```powershell
./mcp-config.ps1 -Instance '实例绝对目录' -Code
```

省略 `-Code` 只启用数据工具。外部服务的代码权限通过命令行的 `--code` 控制。脚本只生成配置，不改动任何外部应用。不要把带本机路径的配置提交到公开仓库。客户端直接启动 Java 进程，stdio 消息采用 UTF-8，每行一个 JSON-RPC 请求。

外部客户端默认看不到游戏内存。按 F7 → 模组联动 → 导出 MCP 快照，生成 `config/boxcrew-mcp-state.json`。外部工具只读这个文件和本实例顶层模组 JAR。快照 15 分钟后读取失效，原文件仍保留，按「清除快照」可移除。快照包含绝对游戏坐标和库存汇总，不含密钥、命令记录、对话、用户名和服务器地址。切换存档后请及时清除或重新导出。

| 工具 | 参数与输出 |
| --- | --- |
| list_mods | 列出安装目录顶层含 fabric.mod.json 的 JAR 的 ID 和版本。安装不代表成功加载 |
| warehouse_state | section 可填 summary、materials、lastClientScan、workbenchesNearby |
| find_classes | mod 填模组 ID，query 填类名片段，例如 malilib、GuiBase |
| read_method | mod、className 和可选的 method。省略方法名查看签名，填写后读取该名称各重载的 JVM 指令与调用关系 |

返回提示 next offset 时，用同一参数追加 offset 继续读取。示例请求如下。

```json
{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"read_method","arguments":{"mod":"chesttracker","className":"red.jackf.chesttracker.api.memory.MemoryBank","method":"getMemory"}}}
```

JAR 通常不含原始 Java 源码。工具使用 Java 25 Class-File API 静态分析编译后的类，不加载目标类，不显示常量字符串，不提供任意文件读取、Shell、游戏命令或下载执行接口。混淆、嵌套依赖和运行时 Mixin 可能导致读到的名称及调用关系与实际运行不同。

参考 [MCP 传输规范](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) 和 [工具规范](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)。
