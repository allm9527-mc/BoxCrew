# BoxCrew 的只读 MCP 接口

BoxCrew 0.3.0 有两个入口。游戏内模型直接通过进程内 JSON-RPC 调用；其他 MCP 客户端可把同一 JAR 当作标准输入输出服务启动。两个入口都不监听网络端口。

## 游戏内使用

1. 在「模型接口」配置兼容 Chat Completions 且支持 tools 的模型。先在「仓库坐标」选择仓区和工作台，再选投影。
2. 用「生成本地清单」和「只盘点库存」完成实际开箱。库存是上一次当前账号盘点的时间点数据，假人模式不会自动导入服务器仓库，取货后需要重新盘点才能得到新库存。
3. 在「模组联动」启用「MCP 数据」，允许模型读取模组 ID、版本、投影材料、工作台位置、仓区和当前维度下相同范围的上次盘点总数。需要检查模组实现时再开启「模组字节码」。两项默认关闭，退出世界会关闭。修改接口地址也会清空密钥并关闭这两项授权。
4. 示例指令可以写「先查上次盘点，再检查 ChestTracker 的 MemoryBank.getMemory 方法，优先安排已有现货，不够的允许合成」。点击「发送给模型」。工具返回会发给你配置的服务商。仅向可信端点开放合适的数据。单次任务最多四轮、八次工具调用，最后仍要核对清单并手动确认执行。
5. 模型接口只接受备料计划。工具返回的信息用于辅助决策，不会自动创建、编译或运行新模组。已编写的联动包括 MaLiLib、Litematica、ChestTracker、Baritone 和 Carpet。其他 JAR 可以检查接口，执行新功能仍需添加适配代码。

## 外部 MCP 客户端

将 BoxCrew 安装在实例的 mods 目录中，保持 Java 25 和 Minecraft 26.1.2 的 Gson 库可用。从仓库根目录使用 PowerShell 7 生成可合并到客户端设置的 JSON。

```powershell
./mcp-config.ps1 -Instance '实例绝对目录' -Code
```

省略 `-Code` 只启用数据工具。外部服务的代码权限通过命令行的 `--code` 控制，独立于游戏内模型开关。脚本只生成配置，不改动任何外部应用。不要把带本机路径的配置提交到公开仓库。客户端直接启动 Java 进程，stdio 消息采用 UTF-8，每行一个 JSON-RPC 请求。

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
