# OAS × OASX 复刻契约（Step 0）

> 状态：**v1 冻结基线** · 2026-12-16
> 定位：本文件是安卓端「前端（Compose）↔ 后端（`:config` / `:script` Python 引擎）」联动的**唯一验收标准**。
> 规则：OASX 的界面与交互 1:1 移植；OASX 与 OAS 之间的 HTTP / WebSocket / SSE 契约，在本项目中等价映射为 `OasApi`（Kotlin）→ `oas_router`（Python）的本地调用与事件推送。**不再新增契约外的自定义 RPC**；确属安卓特有的能力，单列「安卓扩展」命名空间。

---

## 0. 冻结基准

| 角色 | 位置 | 基准版本 | 说明 |
|---|---|---|---|
| 后端（OAS） | `D:/PythonProgram/OnmyojiAutoScript` | 初始冻结 `845c8fe7`（2026-12-12）；**当前运行时 `5d73a2c`（2026-12-17，branch `fix-jp`，dirty）** | 与 `app/src/main/assets/runtime/{manifest,source}.json` 同步；Step 10 补 `/income`、Step 12 同步单源 i18n，均以 `tools/export-runtime.py` 重建 |
| 后端接口清单 | `D:/PythonProgram/oas_openapi.json` | OAS 0.0.0 / 70 paths / 71 operations | 由 OAS FastAPI 导出的 OpenAPI，作为路由清单来源 |
| 前端（OASX） | `D:/PythonProgram/OASX` | `067ccfd5`（`pubspec.yaml` 0.3.25+4，2026-12-10） | 与 `OASX/oasx_v0.3.25_windows.zip` 同版本 |
| 安卓现状 | `D:/PythonProgram/OnmyojiAutoScript-Android` | `1.0.13-jp`（versionCode 25）+ 工作区未提交改动 | 本文档所有「安卓现状」按此状态标注 |

> 注：`UI_SOURCE.md` 仍记录旧参考版本 `3dd8cdaa`（0.3.15）。后续以本文档的 `067ccfd5` 为准，`UI_SOURCE.md` 在下一次 UI 移植批次时同步更新。

---

## 1. 复刻原则（四层，自上而下）

1. **契约层**：OAS 路由 + OASX `ApiClient` 方法 + 响应模型字段，逐字段一致（含错误结构）。
2. **状态机层**：OASX `ScriptService/ScriptModel`（`ScriptState` 0/1/2/3 + `running/pending/waiting`）与 WS 消息协议一致。
3. **控制器层**：OASX 各 `*Controller` 的状态字段、加载顺序、防串页/草稿/超时/联动规则一致。
4. **视图层**：OASX widget 树、布局断点、文案 key 一致；安卓设备能力差异只放在「设备适配层」。

---

## 2. 状态图例

| 标记 | 含义 |
|---|---|
| ✅ | 已按契约实现，字段/语义一致 |
| 🟡 | 有近似实现，但结构、字段、语义或错误处理存在偏差（必须收敛） |
| ❌ | 未实现（或现有实现不是该契约） |
| ➖ | 桌面专属能力，安卓不移植（用设备适配层替代或直接去掉） |
| 🧩 | 安卓自研扩展，不属于 OAS/OASX 契约（可保留，但不得混入契约命名空间） |

---

## 3. 后端路由契约表

> 状态列已于 Step 14（2026-12-18）按当前代码回填；每项的实现与验证记录见 §9 对应 Step。路由语义仍以桌面 OAS 为准，🟡 仅表示安卓侧还有未接通的 UI 入口或有意差异。

### 3.1 脚本与配置（`script_router`，21 paths / 22 operations）

| # | 方法 | 路径 | 请求 | 响应 / 语义 | OASX 调用方 | 安卓现状 |
|---|---|---|---|---|---|---|
| 1 | GET | `/test` | — | `"success"` | `ApiClient.testAddress` | ➖ 本地无 HTTP 服务；用 `DeviceSession` 桥接/连接状态替代 |
| 2 | GET | `/script_menu` | — | `dict[str, list[str]]`，即 `ConfigMenu().gui_menu_list`（分组 → 任务名列表，不含 `TaskList`/`Tools`） | `getScriptMenu` | ✅ Step 1：`oas_router._script_menu` 直接返回 `gui_menu_list`；`OasApi.getScriptMenu`；任务页另用内部 helper `task_catalog()` 提供 label/分组排序（§6） |
| 3 | GET | `/config_list` | — | `list[str]`（`mm.all_script_files()`） | `getConfigList` / `getScriptList` | ✅ Step 1：`_config_list` 返回配置名列表；`OasApi.getConfigList`；预设列表 UI 另用内部读适配 `list_presets` 附 active/running/preview（§6） |
| 4 | POST | `/config_copy` | query `file*`, `template=template` | `list[str]` | `configCopy` | ✅ Step 1：`_config_copy` 返回配置名列表；`OasApi.configCopy`（新建预设/默认模板） |
| 5 | GET | `/config_new_name` | — | `str`（`mm.generate_script_name()`） | `getNewConfigName` | ✅ Step 1：`_config_new_name`；`OasApi.getNewConfigName` |
| 6 | GET | `/config_all` | — | `list[str]`（`mm.all_json_file()`） | `getConfigAll` | ✅ Step 1：`_config_all`；`OasApi.getConfigAll` |
| 7 | POST | `/config/import` | multipart `name`, `file`（UTF-8 JSON） | `{name, file}`；错误 400/409，`detail` 可为 `str` 或 `{message, fields}` | `importConfig` | ✅ Step 1：Binder 以 JSON `body{name, file_text}` 代替 multipart；返回 `{name, file}`，400/409 `detail` 形状与桌面一致（golden 覆盖）；`OasApi.importConfig` |
| 8 | GET | `/config/export` | query `name*` | 脱敏后的配置 JSON（`ConfigManager.redact_config`），bytes | `exportConfig` | ✅ Step 1：`_config_export` 返回脱敏 JSON 文本（Binder 文本化）；`OasApi.exportConfig` |
| 9 | POST | `/config/task/import` | multipart `config_name`, `task_name`, `json_text?`, `file?` | `{config_name, task_name, file, updated}`；400/404 `detail:{message,fields}` | `importTaskJson` | ✅ Step 1：`body{config_name, task_name, json_text|file_text}`；返回与错误结构对齐（golden 覆盖）；`OasApi.importTaskJson` |
| 10 | GET | `/config/task/export` | query `config_name*`, `task_name*` | 脱敏后的单任务 JSON（`{"task_key": {...}}`），bytes | `exportTaskJson` | ✅ Step 1：`_task_export` 返回脱敏单任务 JSON 文本；`OasApi.exportTaskJson` |
| 11 | GET | `/config/task/copy-json` | query `config_name*`, `task_name*` | 未脱敏单任务 JSON | `copyTaskJson` | ✅ Step 1：`_task_copy_json`；`OasApi.copyTaskJson` |
| 12 | PUT | `/config` | query `old_name`, `new_name` | `bool`；运行中先停止并移除进程 | `renameConfig` | ✅ Step 1：`_config_rename` 返回 `bool`；`OasApi.renameConfig`；运行中由 `OasController.renamePreset` 拦截提示先停止 |
| 13 | DELETE | `/config` | query `name` | `bool`；`template` 不可删；运行中先停止 | `deleteConfig` | ✅ Step 1：`_config_delete` 返回 `bool`（保护 `template` 与至少保留一个）；`OasApi.deleteConfig`；运行中拦截同 12 |
| 14 | PUT | `/config/task/copy` | query `task_name*`, `dest_config_name*`, `source_config_name*` | `bool`（`copy_script_task`） | `copyTask`（拖拽复制） | ✅ Step 1 路由/`OasApi.copyTask` 已就绪；🟡 安卓 UI 未接拖拽复制入口 |
| 15 | PUT | `/config/task/group/copy` | 同上 + `group_name*` | `bool`（`copy_task_group`） | `copyGroup` | ✅ Step 1 路由/`OasApi.copyGroup` 已就绪；🟡 安卓 UI 未接拖拽复制入口 |
| 16 | GET | `/{script_name}/start` | path | 启动 `ScriptProcess`，无返回体 | `startScript`（WS 发 `start`） | ✅ Step 2/3：主进程 `OasScriptApi.startScript` 启动 `MonitorService`（action=`engine-schedule`）并置 `ScriptRegistry` RUNNING 广播 `{state:1}`；`oas_router` 保持 501（跨进程边界，由主进程实现） |
| 17 | GET | `/{script_name}/stop` | path | 终止进程，无返回体 | `stopScript`（WS 发 `stop`） | ✅ Step 2/3：主进程 `OasScriptApi.stopScript` 终止 `:script` 进程并广播 `{state:0}`；`oas_router` 保持 501 |
| 18 | GET | `/{script_name}/{task}/args` | path `script_name`, `task` | `ConfigModel.script_task(task)`：`{group: [{name,title,description?,default,value,type,enumEnum?}]}` | `getScriptTask` | ✅ Step 1/4：`_script_args` 直接返回 `script_task(task)`；`OasApi.getScriptTask`；`OasxArgsForm` 已迁移（golden `args_*` 3 例） |
| 19 | PUT | `/{script_name}/{task}/{group}/{argument}/value` | path + query `types*`, `value*` | `bool`；按 `types` 转换（multi_enum/integer/number/boolean/string/date_time/time_delta/time），调 `script_set_arg`；`group=="scheduler"` 后 `update_scheduler()` | `putScriptArg` | ✅ Step 1/4/5：`_script_set_arg` 类型转换 + `script_set_arg` + scheduler `update_scheduler()`；`OasApi.putScriptArg` 成功后 `SchedulerBridge.refresh()`；`OasxArgsForm` 按字段保存 |
| 20 | PUT | `/{script_name}/{task}/sync_next_run` | path + query `target_dt*` | `bool`；`config.task_delay(success=True,target)` + 重算并广播 schedule | `syncScriptTaskNextRun` | ✅ Step 5b：`_script_sync_next_run` 走 `task_delay`；`OasApi.syncScriptTaskNextRun`（置为等待/批量调度） |
| 21 | GET | `/{script_name}/state` | path | 桌面占位 SSE（返回 `Hello, SSE!`，OASX 不使用） | — | ➖ 不实现，以 WS 等价通道替代 |
| 22 | GET | `/{script_name}/log` | path | 桌面占位 SSE（OASX 不使用） | — | ➖ 同上 |
| 23 | WS | `/ws/{script_name}` | 客户端文本命令：`get_state` / `start` / `stop` / `get_schedule` | 服务端两类消息：`{"state": 0\|1\|2\|3}`、`{"schedule": {"running": {"name","next_run"}\|{}, "pending": [{"name","next_run"}], "waiting": [...]}}` | `ScriptServiceWsX`（`script_service_ws.dart`） | ✅ Step 2/3：`ScriptRegistry` 产出 `{state}`/`{schedule}` 帧，`OasScriptApi` 提供 `startScript/stopScript/getState/getSchedule/stateFrame/scheduleFrame/addListener`；`ScriptSession` 只转发 `{schedule}`/`{result}`/`{state}`（一次性、无 sticky）；结果事件见 Step 13 |

### 3.2 日志（`log_router`，5 paths）

| # | 方法 | 路径 | 请求 | 响应 / 语义 | OASX 调用方 | 安卓现状 |
|---|---|---|---|---|---|---|
| 24 | GET | `/logs/{script_name}` | query `cursor?`, `limit_lines=500`, `limit_bytes=262144` | `LogWindowResponse`（见 §4.2） | `getScriptLogWindow` | ✅ Step 4/6：`_logs_window` 返回桌面 `LogWindowResponse`（cursor/older_cursor/live_cursor/has_older/reached_start/line_no/offset/byte_length）；`OasApi.getScriptLogWindow` + 历史页 cursor 翻页（golden 2 例） |
| 25 | GET | `/logs/{script_name}/stream` | 同上 query | SSE 实时追加（基于 `live_cursor`） | `buildScriptLogStreamUri` | ✅ Step 6：Binder 轮询等价实现（`oas_router._logs_stream_poll` 返回 `{events, cursor}`，事件名 `ready/append/rotate/heartbeat/error` 与 SSE 一致）；`OasApi.pollScriptLogStream` + 历史页 1s 轮询循环 |
| 26 | GET | `/logs/errors` | query `date?`, `script_name?`, `limit=100`, `cursor?` | `ErrorLogListResponse`（`items: ErrorLogItem[]`, `next_cursor`, `has_more`） | `getScriptErrorLogs` | ✅ Step 4：`_logs_errors` 返回桌面 `ErrorLogListResponse`（golden 覆盖）；`OasApi.getScriptErrorLogs`；失败任务名/摘要由 🧩 Step 14 扩展路由 `GET /android/logs/errors/meta` 补充（见下方注） |
| 27 | GET | `/logs/errors/{error_id}` | query `log_limit_bytes=262144` | `ErrorDetailResponse`（`ErrorLogText` + `images: ErrorImageInfo[]`） | `getScriptErrorLogDetail` | ✅ Step 4：`_logs_error_detail` 返回桌面 `ErrorDetailResponse`（golden 覆盖）；`OasApi.getScriptErrorLogDetail`；图片经下条接口取回 |
| 28 | GET | `/logs/errors/{error_id}/images/{image_name}` | path | PNG 二进制 | `getScriptErrorImage` / `buildScriptErrorImageUrl` | ✅ Step 4：`_logs_error_image` 以 base64 经 Binder 返回 PNG；`OasApi.getScriptErrorImage` 落盘缓存后供 Compose 显示 |

> 🧩 安卓扩展路由（桌面无，单列扩展命名空间）：`DELETE /logs/errors/{error_id}` / `DELETE /logs/errors`（删除错误记录并返回剩余列表）；`GET /android/logs/errors/meta`（返回各错误目录 `meta.json` 的 `task / taskLabel / summary / errorType / message / config / timeText / finishedAt / imageCount`，按错误目录 id 索引，供错误列表/详情显示中文失败任务名与原因；桌面 `/logs/errors*` 响应形状保持不变）。

### 3.3 统计（`stats_router`，3 paths）

| # | 方法 | 路径 | 请求 | 响应 / 语义 | OASX 调用方 | 安卓现状 |
|---|---|---|---|---|---|---|
| 29 | GET | `/stats/{script_name}/dates` | path | `StatsAvailableDatesResponse` = `{script_name, dates: list[str]}` | `getScriptStatisticsDates` | ✅ Step 1/4：`_stats_dates` 透传 `log_stats_service.list_available_dates`；`OasApi.getScriptStatisticsDates`（golden 覆盖） |
| 30 | GET | `/stats/{script_name}` | path + query `date=YYYY-MM-DD`（必填） | `StatsResponse`（见 §4.3）；非法日期 422 | `getScriptStatisticsDay` | ✅ Step 1/4：`_stats_day` 返回 `build_stats` 原字段（不附加 `date`）；非法日期 422 对齐（golden 覆盖）；`OasApi.getScriptStatisticsDay` |
| 31 | GET | `/stats/{script_name}/stream` | path + query `date`（仅今天） | SSE `StatsUpdateResponse`（`changed_tasks`, `removed_tasks` 增量） | `statistics_controller` SSE | ✅ Step 6：Binder 轮询等价实现（`oas_router._stats_stream_poll` 首帧 `snapshot`、变化时 `update`，非今日 400）；`OasApi.pollScriptStatisticsStream` + 统计页今日 2s 轮询合并 |

### 3.4 主页/服务（`home_router`，11 paths）

| # | 方法 | 路径 | 桌面语义 | OASX 调用方 | 安卓替代 / 现状 |
|---|---|---|---|---|---|
| 32 | GET | `/home/test` | `{message:'test'}` | `testAddress` | ➖ 连接状态由 `DeviceSession` 提供 |
| 33 | GET | `/home/home_menu` | `{Home:[], Updater:[], Tool:[]}` | `getHomeMenu` | ➖ 安卓只有主页/设置，无此菜单 |
| 34 | GET | `/home/image_server_info` | 桌面 ZeroRPC 图像服务信息 | —（OASX 未调用） | ➖ 安卓内嵌 `ImageRuntime`；工具页诊断替代 |
| 35 | GET | `/home/ocr_server_info` | 桌面 ZeroRPC OCR 服务信息 | —（OASX 未调用） | ➖ 安卓内嵌 RapidOCR；工具页诊断替代 |
| 36 | POST | `/home/notify_test` | 用配置的推送渠道发测试通知 | `notifyTest` | ❌ 无对应路由（安卓本地通知 `MonitorService` 已可用，未提供测试通知入口；非核心） |
| 37 | GET | `/home/kill_server` | 关闭图像/OCR 服务并标记退出 | `killServer` | ➖ 安卓 `stopService` / 杀进程替代 |
| 38 | GET | `/home/update_info` | OAS 仓库更新信息 | `getUpdateInfo` | ➖ `ApkUpdateManager` / `RuntimeUpdater` 自有模型 |
| 39 | GET | `/home/execute_update` | 拉取 OAS 更新 | `getExecuteUpdate` | ➖ 同上 |
| 40 | PUT | `/home/chinese_translate` | ~~上传中文翻译表~~（OAS `5d73a2c6` 已移除；翻译改为后端 `assets/i18n/zh-CN.json` 单源下发） | —（OASX 仍保留旧方法但不再依赖） | ➖ 安卓不提供上传入口 |
| 41 | GET | `/home/additional_translate` | `{en-US: {...}, zh-CN: {...}}`：`assets/i18n/<lang>.json` 按任务分组后递归扁平化（`I18n.load_additions`） | `getAdditionalTranslate` → `LocaleService.refreshTransFromRemote` 追加到 GetX 翻译表 | ✅ 安卓 `labels()` 直接读取运行时 `assets/i18n/zh-CN.json` 并扁平化（同源，无需走 HTTP）；`oasx_labels.py` 静态文案兜底 |
| 42 | GET | `/home/export_diagnostic` | 打包诊断 zip，`{success,path,error?}` | —（OASX 未调用） | 🟡 `DeviceSession.diagnosticsReport()` 文本 + `ErrorLogMarkdownExporter`（MD 含日志/截图），无桌面 zip/统一结构 |

### 3.5 标注工具（`tool_router`，30 paths，全部 ➖ 桌面专属，不移植）

安卓端工具页只有「OAS 识别与任务」「运行记录」；标注器依赖桌面鼠标/模拟器窗口，不在复刻范围。路径清单：

```
GET    /tool/annotator
POST   /tool/annotator/api/session
GET    /tool/annotator/api/session/{session_id}
DELETE /tool/annotator/api/session/{session_id}
POST   /tool/annotator/api/session/{session_id}/close
POST   /tool/annotator/api/images/upload
GET    /tool/annotator/api/images
GET    /tool/annotator/api/images/{session_id}/{image_id}
DELETE /tool/annotator/api/images/{session_id}/{image_id}
POST   /tool/annotator/api/images/delete-batch
POST   /tool/annotator/api/images/clear
GET    /tool/annotator/api/configs
GET    /tool/annotator/api/tasks
GET    /tool/annotator/api/tasks/{task_name}/json
GET    /tool/annotator/api/rules/schema
GET    /tool/annotator/api/rules/load
GET    /tool/annotator/api/rules/source
POST   /tool/annotator/api/rules/source/create
POST   /tool/annotator/api/rules/source/delete
GET    /tool/annotator/api/rules/image-preview
POST   /tool/annotator/api/rules/image/delete
POST   /tool/annotator/api/emulator/start
POST   /tool/annotator/api/preview/start
POST   /tool/annotator/api/emulator/stop
POST   /tool/annotator/api/preview/stop
GET    /tool/annotator/api/emulator/status
GET    /tool/annotator/api/preview/status
POST   /tool/annotator/api/emulator/capture
POST   /tool/annotator/api/preview/capture
POST   /tool/annotator/api/rules/test
POST   /tool/annotator/api/rules/save
POST   /tool/annotator/api/images/crop-save
```

> 另：`tool_router.py:382` 的 `WS /tool/annotator/ws/{session_id}` 未出现在 OpenAPI 中，同样不移植。

### 3.6 资产/收益（`income_router`，4 paths / 5 operations）

桌面 `module/server/income_router.py`（`prefix="/income"`），Step 10 起安卓 `oas_router.py` 已 1:1 实现并纳入 golden diff。

| # | 方法 | 路径 | 请求 | 响应 / 语义 | OASX 调用方 | 安卓现状 |
|---|---|---|---|---|---|---|
| 43 | GET | `/income/{script_name}/dates` | path | `IncomeDatesResponse` = `{script_name, dates: ["YYYY-MM-DD", ...]}`（新→旧，只含真有快照的日期） | `getScriptIncomeDates` | ✅ `oas_router._income_dates_route`；`OasApi.getScriptIncomeDates` |
| 44 | GET | `/income/{script_name}/history` | query `days=30`（1..3650，越界 422）、`end=YYYY-MM-DD?`（非法 422） | `IncomeHistoryResponse` = `{script_name, days, start, end, records:[{date, values:{field:int}}]}`（升序，只含真有记录的日期） | `getScriptIncomeHistory` | ✅ `_income_history_route`；`OasApi.getScriptIncomeHistory(script, days=7, endDate=)` |
| 45 | GET | `/income/{script_name}` | query `date=YYYY-MM-DD`（必填，缺 422 / 非法 422） | `IncomeDayResponse` = `{script_name, date, collected_at, baseline_date, baseline_collected_at, items:[{name, value, delta}]}`；无快照 404 `No income snapshot on {date}`。当天多次执行时取最后一条快照，基准为早于它的最近一条快照（可为同日上一次，此时 `baseline_date == date`） | `getScriptIncomeDay` | ✅ `_income_day_route`；`OasApi.getScriptIncomeDay`（404 → `null`） |
| 46 | DELETE | `/income/{script_name}/{date_text}` | path `YYYY-MM-DD`（非法 422） | `IncomeDeleteResponse` = `{script_name, deleted:[...], remaining:int}`；当天无记录 404 `No income record on {date}` | —（OASX 无删除 UI，桌面保留） | ✅ `_income_delete_day_route`（路由对齐，UI 未提供删除入口） |
| 47 | DELETE | `/income/{script_name}` | query `dates=a,b`（逗号分隔；空=全部；非法 422） | `IncomeDeleteResponse` | — | ✅ `_income_delete_records_route` |

> 422 细节：非法日期 `detail = "Invalid date format, expected YYYY-MM-DD"`；缺 `date` 为 FastAPI 缺参结构 `[{"type":"missing","loc":["query","date"],"msg":"Field required","input":null}]`。路由通过 `module.log_income` 读写 `<root>/log/income/<配置名>.jsonl` 与 `<root>/log/<日期>_<配置名>.txt`（`_income_module()` 将 `INCOME_LOG_DIR/INCOME_STORE_DIR` 指到运行时根目录）。

---

## 4. 核心响应模型（逐字段契约）

### 4.1 任务参数（`GET /{script}/{task}/args`）

```jsonc
{
  "<groupName>": [
    {
      "name": "field_key",          // string，ArgumentModel.title 实际取此字段
      "title": "显示标题",           // string，缺省为 underscore(name)
      "description": "说明",         // string，可选
      "default": <defaultValue>,    // any
      "value": <currentValue>,      // any（date_time: "YYYY-MM-DD HH:MM:SS"；time: "HH:MM:SS"；time_delta: "D HH:MM:SS"；multi_enum: string[]）
      "type": "boolean|integer|number|string|enum|multi_enum|date_time|time|time_delta|...",
      "enumEnum": ["选项1", "选项2"] // 可选，仅 enum / multi_enum
    }
  ]
}
```

- 单字段分组（标量顶层字段）也按 `{key: [{name:key, ...}]}` 返回，`group` 与 `argument` 同名（`script_set_arg` 按此识别）。
- 隐藏字段由 `model_dump(context={'hide':True}) == 0xABCDEF` 过滤，安卓端不得自行增删规则，应直接复用 `ConfigModel.script_task`。

### 4.2 日志窗口（`GET /logs/{script_name}` → `LogWindowResponse`）

SSE（`/logs/{script_name}/stream`）事件：`ready`（`script_name, file_name, exists, cursor`）、`append`（`script_name, file_name, next_cursor, lines[]`）、`rotate`（`from_file, to_file, cursor`）、`heartbeat`、`error`（`code, message`）。

```jsonc
{
  "script_name": "android",
  "window": {
    "from": {"file_name": "2026-12-16_android.txt", "offset": 12345, "line_no": 120}, // 可为 null
    "to":   {"file_name": "...", "offset": 45678, "line_no": 200}
  },
  "older_cursor": "…",            // string|null：向更旧日志翻页
  "live_cursor": "…",             // string：实时追加订阅起点
  "has_older": true,
  "reached_start": false,
  "limits": {"limit_lines": 500, "limit_bytes": 262144, "max_line_bytes": 4096},
  "lines": [
    {
      "file_name": "2026-12-16_android.txt",
      "line_no": 120,             // 1-based
      "offset": 12345,            // 行首字节偏移
      "byte_length": 88,          // 含行尾换行
      "text": "…",                // 展示文本（不含换行）
      "line_truncated": false
    }
  ]
}
```

### 4.3 统计（`GET /stats/{script_name}?date=` → `StatsResponse`）

```jsonc
{
  "script_name": "android",
  "total_runtime_seconds": 1234.5,
  "total_task_run_count": 12,
  "total_battle_count": 340,
  "tasks": {
    "Orochi": {
      "run_count": 2,
      "total_duration_seconds": 600.0,
      "battle": {"count": 100, "avg_duration_seconds": 5.2} | null,
      "runs": [
        {"start_time": "…", "end_time": "…", "duration_seconds": 300.0,
         "battle": {"count": 50, "avg_duration_seconds": 5.1} | null}
      ]
    }
  }
}
```

- `GET /stats/{script}/dates`：`{"script_name": "...", "dates": ["2026-12-16", ...]}`。
- `GET /stats/{script}/stream?date=`：仅今天支持，SSE 推送 `StatsUpdateResponse`
  `{"script_name","total_runtime_seconds","total_task_run_count","total_battle_count","changed_tasks":{...},"removed_tasks":[...]}`。
  SSE 事件名：`snapshot`（首帧完整 `StatsResponse`）、`update`（`StatsUpdateResponse`）。

### 4.4 错误日志（`/logs/errors*`）

- `ErrorLogItem`：`id, directory, script_name?, timestamp_ms, time, legacy, log_size, image_count`
- `ErrorLogListResponse`：`date?, script_name?, items[], next_cursor?, has_more`
- `ErrorDetailResponse`：`id, directory, script_name?, timestamp_ms, time, legacy, log: ErrorLogText{file_name, content, size, limit_bytes, truncated}, images: ErrorImageInfo[{name,size,modified_time,url}]`
- 日志服务业务错误的 HTTP `detail` 形状：`{"code": "...", "message": "..."}`（`LogServiceError`）。

### 4.5 导入/导出返回

- 配置导入：`{name, file}`；导出：脱敏 JSON 文件字节。
- 任务导入：`{config_name, task_name, file, updated}`；导出：`{"task_key": {...}}` 脱敏 JSON；`copy-json`：未脱敏对象。
- 错误结构：`HTTPException.detail` 可以是字符串，或 `{message: str, fields: [{field, message}]}`（OASX `config_transfer_models.dart` 的 `_configTransferErrorMessage` 依赖此结构）。

### 4.6 运行状态与事件（WS 等价协议）

| 项 | 契约 |
|---|---|
| 状态值 | `ScriptState`: `0=inactive, 1=running, 2=warning, 3=updating`（OASX `config_model.dart`） |
| 客户端命令 | `get_state`、`get_schedule`、`start`、`stop` |
| 服务端消息 1 | `{"state": <0\|1\|2\|3>}` |
| 服务端消息 2 | `{"schedule": {"running": {"name": "...", "next_run": "YYYY-MM-DD HH:MM:SS"} \| {}, "pending": [{"name","next_run"}], "waiting": [{"name","next_run"}]}}` |
| 连接语义 | `connected` ≠ `running`；状态只信服务端 `state` 帧；传输断开/重连失败 → 前端呈现 `warning`，连接关闭 → `updating`（`script_service_ws.dart`） |
| `start` 语义 | 建立绑定 → 服务端置 `running` 并广播 `state=1` → 子进程启动 → 推 schedule 帧 |
| `stop` 语义 | 服务端广播 `state=0` → 终止子进程 → 清理模型 |

> 安卓映射：`ScriptSession`（:script）→ `IScriptCallback.onState/onLog/onError`（Binder）→ 主进程 `ScriptRegistry`。payload 只含上表两种消息，不混入 `message` / `result` 常驻字段；任务结果为独立的一次性 `{result}` 事件（`publishState` 仅转发当次 payload、不重放，`MonitorService.handleResult` 消费一次；Step 13 起带中文 `taskLabel`；Step 16 起 `TaskEnd` 的 `message` 置空、内部 `GotoMain` 成功帧不再发布）。
>
> 连接建立后服务端立即先推一帧 `{state}` 与一帧 `{schedule}`；`start`/`stop` 也会广播 `{state}`；客户端可随时发送 `get_state` / `get_schedule` 拉取当前值。

### 4.7 OASX 前端模型（需在 Kotlin 1:1 建类）

| OASX 模型/文件 | 字段 |
|---|---|
| `ScriptModel`（`home/models/config_model.dart`） | `name`, `state: ScriptState`, `runningTask: TaskItemModel`, `pendingTaskList`, `waitingTaskList` |
| `TaskItemModel`（`home/models/taskitem_model.dart`） | `scriptName`, `taskName`, `nextRun`, `groupName?` |
| `ArgumentModel` / `GroupsModel`（`args_controller.dart:440-490`） | `name→title`, `value`, `type`, `description?`, `enumEnum?`, `minimum?`, `maximum?`, `defaultValue?` |
| `ScriptLogWindow` 系列（`log/models/script_log_window_models.dart`） | 同 §4.2 |
| `ScriptErrorLogList/Item/Text/Detail`（`log/models/script_error_log_models.dart`） | 同 §4.4 |
| `ScriptStatisticsDateList/Day/Update`（`home/models/script_statistics_models.dart`） | 同 §4.3 |
| `ConfigImportResult/ConfigExportResult/TaskImportResult/TaskExportResult`（`api/config_transfer_models.dart`） | 同 §4.5 |
| `ScriptIncomeDates/Day/Item/History/Record/TrendPoint`（`home/models/script_income_models.dart`） | 同 §3.6；`OasModels.kt` 已建 `OasIncomeDates/OasIncomeDay/OasIncomeItem/OasIncomeHistory/OasIncomeRecord/OasIncomeTrendPoint` |

### 4.8 资产/收益（`/income/*` → `Income*Response`）

```jsonc
// GET /income/{script}/dates
{"script_name": "android", "dates": ["2026-12-17", "2026-12-16"]}

// GET /income/{script}?date=2026-12-16
{
  "script_name": "android",
  "date": "2026-12-16",
  "collected_at": "2026-12-16 18:30:00", // 当天最后一条快照的采集时间
  "baseline_date": "2026-12-16",         // 上一次快照的日期；同日多次执行时与 date 相同；无则 ""
  "baseline_collected_at": "2026-12-16 09:00:00", // 基准快照采集时间；无基准则 ""
  "items": [                            // 顺序同 INCOME_FIELDS（16 项）
    {"name": "gold", "value": 14500000, "delta": 250000},
    {"name": "sakura_mochi", "value": -1, "delta": null}   // -1 = 未读取，不按 0 计
  ]
}

// GET /income/{script}/history?days=7&end=2026-12-16
{
  "script_name": "android",
  "days": 7,
  "start": "2026-12-10",
  "end": "2026-12-16",
  "records": [{"date": "2026-12-14", "values": {"gold": 14000000, "…": 0}}]
}

// DELETE /income/{script}/{date} 或 DELETE /income/{script}?dates=a,b
{"script_name": "android", "deleted": ["2026-12-16"], "remaining": 1}
```

- 16 个字段顺序：`gold, jade, ap, soul_jade, mystery_amulet, present_amulet, gold_ofuda, ofuda, sca_orochi_scales, sca_reverse_scale, sca_demon_souls, sca_picture_book, spirit_key, obsession_ticket, sakura_mochi, hyakki_ticket`。
- 日汇总存储（`module/log_income.py`）：每次执行向 `log/income/<配置名>.jsonl` **追加**一条快照（同一天可多条）；`dates`/`history`/`day` 取当天最后一条作为当日值；`day` 的差值基准是时间早于该快照的最近一条快照（`_store_records` + 日志兜底按 `dt` 升序，`find_income_previous`），因此同日多次执行时对比同日上一次。
- 基准文案（OASX `_MetaLine._baselineLabel`）：`baseline_date == date` → `同日上次 HH:mm`（无时间戳时只显示 `同日上次`）；跨日且基准有时间戳 → `MM-DD HH:mm`；跨日无时间戳 → `MM-DD`；无基准 → `暂无对比基准`。页脚：`差值对比上一次执行快照（同日多次执行时对比同日上次）；未读取项显示「未读取」，不按 0 计算。`
- OASX `HomeIncomeController`：`dates/day/trend` 分开 loading + 请求序号失效；`loadIncome(preferredDate)` → dates → `chooseIncomeDate(dates, today, preferred)`；趋势 `getScriptIncomeHistory(days:7, endDate:selectedDate)`；重绑同一脚本保留展开趋势，切脚本/离开面板重置；`toggleTrend` 展开/收起，切日期时若展开则重载。
- OASX 前端格式化：`formatIncomeDisplayNumber`（中文 万/亿，<1万 千分位）、`formatIncomeDelta`（null→`—`，正数 `+`）、`formatIncomeCollectedAt`（`MM-DD HH:MM`）、`formatIncomeMonthDay`（`MM-DD`）、`buildIncomeTrendPoints`（跳过 -1，change 相对上一个有值点）。

---

## 5. OASX 前端联动清单（控制器/模型 → 安卓落点）

| OASX 源文件 | 职责 | 安卓目标文件 | 现状 |
|---|---|---|---|
| `lib/api/api_client.dart` + `api_client_*.dart` | HTTP 客户端、统一错误/重试/无缓存策略 | `api/OasApi.kt` + `api/OasModels.kt`（镜像全部 extension 方法） | ✅ Step 1/4/5b/6/10/14：`OasApi` 统一走 `engine.call("oas_call", ...)` 信封；`start/stop` 由 `api/OasScriptApi.kt` 提供 |
| `lib/service/script_service.dart`、`script_service_ws.dart`、`script_service_config.dart`、`script_service_auto.dart` | 每配置一个 `ScriptModel`；WS 连接/命令/重连状态映射 | `script/ScriptRegistry.kt`、`api/OasScriptApi.kt`；改造 `MonitorService.java`、`ScriptSession.java`、`ScriptProcessController.java` | ✅ Step 2/3：每预设 `PresetState{state, schedule}` + 监听广播；`{state}`/`{schedule}` 帧与 OASX 同形 |
| `lib/service/websocket_service.dart`、`websocket_client.dart` | WS 传输与重连 | `IScriptCallback` + Binder 回调（主进程 `ScriptRegistry`） | ✅ Step 2/3：`ScriptSession.publishState` 仅转发本次 `{schedule}`/`{result}`/`{state}`，`result` 一次性（Step 13 补中文 taskLabel/status） |
| `lib/modules/args/controllers/args_controller.dart` + `args/widgets/*` | 参数分组加载、按字段保存、dirty/error/draft、`loadRevision` 防串页、日期/时间/TimeDelta/multi_enum 控件 | `ui/OasxArgsForm.kt`、`ui/TaskEditor.kt`、`ui/OasxMultiEnumField.kt`、`ui/WheelDateTimePicker.kt`、`NativeFormStyle.java` | ✅ Step 4/5：数据源改 `GET /args`；`OasArgsDraftModel` 按 `group.name` 记 dirty/invalid、按字段 `PUT value`、按 type 分派控件与校验；防串页用 `editing/editorPreset` 校验 + `editorRevision`（未单建 `loadRevision`） |
| `lib/modules/home/controllers/dashboard_controller*.dart` | 配置列表/状态筛选、选中集、批量 quick schedule（5s 超时）、关联配置 scope、工作台布局、拖拽复制 | `ui/OasController.kt`、`ui/HomeScreen.kt`、`ui/TaskScreen.kt`、`ui/HomeHeader.kt`、`FloatingOverlayController.kt`、`engine/TaskDashboard.kt` | ✅ Step 5b/8：任务页/预设管理走 `OasApi`，模型由「`task_catalog` + 调度帧」驱动（对齐 `ScriptModel`），悬浮窗共用 `TaskDashboard`；🟡 未接拖拽复制 UI（`copyTask/copyGroup` 路由与 API 已就绪）、未做关联配置 scope |
| `lib/modules/home/controllers/statistics_controller.dart` + `script_statistics_models.dart` + 统计 widgets | dates/day/SSE 增量、图表指标与排序、历史轴 | `ui/StatisticsScreen.kt`、`ui/DateDistribution.kt` | ✅ Step 4/6：`OasApi.getScriptStatistics*` + `pollScriptStatisticsStream`（2s 轮询等价 SSE，首帧 `snapshot`、`update` 合并 changed/removed） |
| `lib/modules/home/controllers/income_controller.dart` + `script_income_models.dart` + `income_panel.dart` + `income_trend_section.dart` + `assets/images/income/*.png` | 资产页：dates/day/近 7 天趋势、日期 chip + 更多、核心/其他资源卡、趋势折线图 + 每日明细 | `OasController.kt`（收益状态机）、`ui/IncomeScreen.kt`、`OasApi.kt`（`getScriptIncome*`）、`res/drawable/ic_income_*.png`（16 个） | ✅ Step 10/11：`/income/*` 契约路由 + 面板 1:1 移植（含同日多次执行基准文案）；窄屏第 5 页「资产」/宽屏右栏第 3 项（宽屏布局未真机旋转验证） |
| `lib/modules/log/*`（`script_log_controller.dart`、`script_log_browser_*.dart`、`models/*`） | 日志窗口 cursor 翻页、live 流、错误日志列表/详情/图片 | `ui/HomeScreen.kt`（日志面板）、`OasController.kt`（`openHistory/loadHistory/errors`）、`ui/ErrorLogMarkdownExporter.kt` | ✅ Step 4/6/9/14：cursor 窗口 + 1s live 轮询等价 SSE；错误列表/详情/图片/删除（🧩 扩展）；`GET /android/logs/errors/meta` 补中文任务名/摘要，MD 导出同步 |
| `lib/modules/settings/controllers/settings_controller.dart`、`settings_view.dart`、`system_card.dart` | 桌面服务地址/更新/主题/托盘/退出 | `ui/SettingsScreen.kt`、`ui/SystemSettings.kt`、`DeviceSession.java` | 🟡 设备能力适配（Shizuku/ADB/虚拟屏/悬浮窗）替代桌面项（有意差异） |
| `lib/modules/server/controllers/server_controller.dart` | 桌面 OAS 部署/启动/日志 | 无（➖ 桌面专属） | ➖ |
| `lib/modules/common/widgets/*`、`lib/config/theme.dart` | 导航壳、标题、主题、弹窗 | `ui/AppScreen.kt`、`ui/BottomNavigation.kt`、`ui/Theme.kt`、`ui/DesignTokens.kt` | ✅/🟡 见 `UI_SOURCE.md` |
| `lib/translation/*` | 全部中文文案 | `android_oas/oasx_labels.py`、`android_oas/task_titles.py`、运行时 `assets/i18n/zh-CN.json` | ✅ Step 12：1173 条静态文案 + 运行时单源扁平化覆盖（`bootstrap.labels()`）；`contract_test` 覆盖审计 0 缺失 |

---

## 6. 安卓现有自定义 RPC ↔ 契约差距（Step 1 替换清单）

> Step 8 已清理无 UI 调用的旧 RPC；下表按 Step 14 现状回填。当前仍保留的本地读适配/进程入口（`list_presets`、`task_catalog`、`schedule_view`、`labels`、`initialize`、`start_scheduler`、`refresh_schedule`）均非 HTTP 契约路由，属「契约适配层内部 helper」，不得再扩展为业务写入口。

| 现有方法（`bootstrap.py` / Java 调用） | 对应 OAS 契约 | 现状 / 处理 |
|---|---|---|
| `preset_bundle(preset)` | `/config_list` + `/script_menu` + dashboard | ✅ Step 8：已删除；`OasController.loadPresetBundle` 由 `list_presets` + `task_catalog` + 调度帧（live 或 `schedule_view`）组装；`active/running/preview` 仅 UI 派生 |
| `list_presets()` / `create_preset()` / `rename_preset()` / `delete_preset()` / `export_preset()` | `/config_list`、`/config_copy`、`/config_new_name`、`/config_all`、`PUT/DELETE /config`、`/config/export`、`/config/import` | ✅ Step 1/5b/8：写路径全部走契约路由；`create/rename/delete/export_preset` 已删除；仅保留 `list_presets` 读适配（附 active/running/preview） |
| `task_config(name,preset)` | `GET /{script}/{task}/args` | ✅ Step 4/8：UI 改调 `OasApi.getScriptTask`；`task_config`/`_task_config` 已删除 |
| `save_task_config(name,data,preset)` | `PUT /{script}/{task}/{group}/{arg}/value` | ✅ Step 4/5/8：按字段保存；整表单覆盖与 `_served_scheduler`/`_served_file` 已删除 |
| `set_task_enabled` / `quick_run_task` / `quick_wait_task` / `set_task_next_run` | `PUT /{script}/{task}/{group}/{arg}/value`（scheduler 组）+ `PUT /{script}/{task}/sync_next_run` | ✅ Step 5b/8：统一走 `OasApi.putScriptArg` / `syncScriptTaskNextRun`（`SchedulerBridge.refresh()` 触发重算）；旧 RPC 与 `bulk_quick_schedule` 已删除，批量调度在前端逐任务调用 |
| `schedule_view(preset)` | WS `get_schedule` / `{schedule}` 帧 | ✅ Step 2/3/8：运行中读 `ScriptRegistry` live 帧，空闲时 `schedule_view` 产出同形 `{running,pending,waiting}`；`OasController` 与悬浮窗共用 `TaskDashboard.rows` |
| `catalog(settings)` / `labels()` | `/script_menu` + 文案 | ✅ `catalog` 为内部 helper（`task_catalog` 复用）；`task_catalog`/`labels` 保留为本地读适配；`/script_menu` 契约路由已实现 |
| `import_task_json` / `export_task_json` | `/config/task/import`、`/config/task/export`、`/config/task/copy-json` | ✅ Step 1/4/8：UI 走 `OasApi.importTaskJson/exportTaskJson/copyTaskJson`；旧 RPC 已删除 |
| `log_dates` / `read_log` / `delete_log` | `GET /logs/{script_name}`、`/logs/{script_name}/stream` | ✅ Step 4/6/8：改 cursor 窗口 + 1s live 轮询；按 OASX 去掉按天选择与日志文件删除；旧 RPC 已删除 |
| `list_error_logs` / `get_error_log` / `delete_error_log` | `/logs/errors`、`/logs/errors/{id}`、`/logs/errors/{id}/images/{name}` | ✅ Step 4/9/14：列表/详情/图片走桌面契约（图片 base64 经 Binder）；删除为 🧩 `DELETE /logs/errors*` 扩展路由；🧩 `GET /android/logs/errors/meta` 补 `meta.json` 的任务名/摘要；旧 RPC 已删除 |
| `stats_dates` / `stats_day` | `/stats/{script}/dates`、`/stats/{script}?date=`、`/stats/{script}/stream` | ✅ Step 4/6/8：走 `/stats/*` 契约路由 + 2s 轮询等价 SSE；旧 RPC 已删除 |
| `income_dates/day/history/delete` | `/income/{script}/dates`、`/income/{script}?date=`、`/income/{script}/history`、`DELETE /income/{script}/{date}`、`DELETE /income/{script}?dates=` | ✅ Step 10/11：桌面 `/income/*` 契约路由（`/android/income/*` 扩展与 `bootstrap.income_*` 已删除）；运行时含 `module/log_income.py`；资产页接入首页；golden 12 例覆盖 |
| `labels` / `initialize` / `start_scheduler` / `refresh_schedule` | 进程内部接口 | ✅ `labels` 本地资源（静态文案 + 运行时 zh-CN 单源）；`initialize/start_scheduler` 为 `:config`/`:script` 进程入口；`refresh_schedule` 由 `OasApi` 写调度后经 `SchedulerBridge.refresh()` 触发 |

---

## 7. Step 1 验收清单（契约层实现完成的定义）

> 已按 Step 14 现状勾选；未完全按原计划落地的项在条目内注明实际实现方式。

- [x] `OasApi`（Kotlin）方法覆盖 §3 所有非 ➖ 路由（`start/stop` 由主进程 `OasScriptApi` 等价实现；错误日志 meta 为 🧩 扩展路由），返回 §4 的 Kotlin 数据类（`api/OasApi.kt` + `api/OasModels.kt`）。
- [x] `oas_router.py` 的路由名与 OAS 路径一一对应，内部调用原 OAS 实现（`script_task` / `script_set_arg` / `copy_script_task` / `ConfigManager.*` / `log_service` / `log_stats_service` / `log_income`）。
- [x] `GET /{script}/{task}/args` 与桌面 OAS 同配置同任务输出一致（`golden_diff` `args_orochi/args_activity/args_script` 3 例逐字段对比）。
- [x] 按字段保存：`scheduler` 组写入后 `update_scheduler()` + `SchedulerBridge.refresh()` 广播新 `schedule`；普通参数只改该字段（`OasxArgsForm` 逐字段 `PUT value`）。
- [x] 错误结构：非法 JSON / 重名 / 不存在配置 / 非法日期返回与 OAS 相同的 `detail`（`str` 或 `{message, fields}`；golden `error_*` 例覆盖）。
- [x] 日志窗口：cursor 翻页、`older_cursor/live_cursor`、`has_older/reached_start`、`line_no/offset/byte_length` 与桌面 `log_service` 一致（golden `logs_window*` 2 例）。
- [x] 统计：同一份日志样本，桌面 `log_stats_service.build_stats` 与安卓 `stats_day` 输出字段一致（golden `stats_dates/stats_day` 2 例）。
- [x] WS 等价通道：`get_state/get_schedule/start/stop` + `{state:int}` / `{schedule}` 两消息；`result` 为一次性事件（`ScriptSession.publishState` 无 sticky，Step 2/3/13）。
- [x] 契约夹具与覆盖率：以 `tools/golden_seed.py` + `tools/golden_fixtures/oas_golden.json`（桌面真实响应，31 例）与 `tools/contract_test.py`（29 组，含错误/边界/扩展路由）落地；未按 `tests/contract/fixtures/<route>/` 目录拆分，也未接入 CI（当前为本地命令运行）。

---

## 8. 附录：本文件的生成依据

| 内容 | 来源 |
|---|---|
| 70 paths / 71 operations 与参数、响应 schema | `D:/PythonProgram/oas_openapi.json` |
| 路由语义、错误码、响应字段 | `OnmyojiAutoScript/module/server/{script_router,log_router,stats_router,home_router,script_process,log_stats,income_router}.py`、`module/log_income.py`、`module/config/config_model.py`（`script_task`/`script_set_arg`）、`module/config/config_menu.py`、`assets/i18n/zh-CN.json` |
| 安卓扩展路由（🧩） | `oas_router._logs_error_delete`（`DELETE /logs/errors/{id}`、`DELETE /logs/errors`）、`_logs_error_meta`（`GET /android/logs/errors/meta`） |
| OASX 调用方式与模型字段 | `OASX/lib/api/api_client*.dart`、`lib/service/script_service*.dart`、`lib/modules/{args,home,log}/...` |
| 安卓现状 | `android_oas/bootstrap.py`、`engine/ConfigEngineClient.java`、`script/ScriptSession.java`、`MonitorService.java`、`ui/OasController.kt` 等（`1.0.13-jp` + 工作区改动） |
| 前序审计（遗留缺陷） | `.workbuddy/memory/2026-12-16.md`、`.workbuddy/memory/2026-12-15.md` |

---

## 9. 实施进度（滚动更新）

### Step 1（契约层）— 2026-12-16 已落地部分

新增文件：

| 文件 | 内容 |
|---|---|
| `app/src/main/python/android_oas/oas_router.py` | 与 OAS FastAPI 路由同构的本地适配层；统一 JSON 请求/响应信封 `{ok,status,body,detail}` |
| `app/src/main/python/android_oas/bootstrap.py` | 新增 `oas_call(request_json)` 入口（`:config` 经现有 `IConfigEngine.call` 即可调用，无需改 AIDL） |
| `app/src/main/java/com/oas/android/api/OasApi.kt` | Kotlin `OasApi`，镜像 OASX `ApiClient` 方法（config / task transfer / args / logs / stats） |
| `app/src/main/java/com/oas/android/api/OasModels.kt` | 对应 §4 的 Kotlin 模型（`OasArgument`、`OasLogWindow`、`OasErrorLog*`、`OasStats*`、`OasSchedule`、`OasScriptState` 等） |
| `tools/contract_test.py` | 契约测试：解压 runtime → 初始化 bootstrap → 覆盖 18 组路由/错误/边界断言 |

已实现路由（全部复用 OAS 原实现）：

- 菜单与配置：`GET /test`、`/script_menu`、`/config_list`、`/config_new_name`、`/config_all`、`POST /config_copy`、`POST /config/import`、`GET /config/export`、`PUT /config`、`DELETE /config`
- 任务传输：`POST /config/task/import`、`GET /config/task/export`、`GET /config/task/copy-json`、`PUT /config/task/copy`、`PUT /config/task/group/copy`
- 参数读写：`GET /{script}/{task}/args`（`ConfigModel.script_task`）、`PUT /{script}/{task}/{group}/{arg}/value`（类型转换 + `script_set_arg` + scheduler 组 `update_scheduler`）、`PUT /{script}/{task}/sync_next_run`（`task_delay`）
- 日志：`GET /logs/{script}`（cursor 窗口）、`GET /logs/errors`、`GET /logs/errors/{id}`、`GET /logs/errors/{id}/images/{name}`（Binder 传输用 base64）
- 统计：`GET /stats/{script}/dates`、`GET /stats/{script}?date=`（返回 `log_stats_service.build_stats` 原字段，不再附加 `date`）

传输约定与安卓适配（实现细节，不改变契约语义）：

- multipart 导入改由 JSON `body` 携带 `{name, file_text}` / `{config_name, task_name, json_text|file_text}`；导出与图片响应以文本/base64 经 Binder 返回。
- `config_list/config_all` 过滤 `_RESERVED_PRESETS`（`template` 仅存在于文件时进入 `config_all`）；删除预设额外保护「至少保留一个」与保留名。
- `oas_router` 对 `ConfigManager._is_model_type` 做 Python 3.10 `GenericAlias` 兼容补丁（否则含 `list[...]` 字段的配置导入校验抛 `TypeError`）。
- 日志服务把 `LOG_ROOT/ERROR_LOG_ROOT` 指向引擎 `log/`，并让含 `_` 的安卓预设名按完整名匹配。
- `OasApi.putScriptArg(group=scheduler)` / `syncScriptTaskNextRun` 成功后调用 `SchedulerBridge.refresh()`，等价于桌面 `update_scheduler + broadcast_state`。

验证：

```
D:/PythonProgram/OnmyojiAutoScript/toolkit/python.exe tools/contract_test.py
# CONTRACT TESTS PASSED: 18 groups
./gradlew.bat :app:compileDebugKotlin --offline   # BUILD SUCCESSFUL
```

### 尚未完成（按路线图后续步骤）

- [x] `GET /{script}/start|stop` 与 `WS /ws/{script}` 等价状态通道（当前 `oas_router` 返回 501）：Step 2/3 已落地（主进程 `OasScriptApi` + `ScriptRegistry` 实现；`oas_router` 的 `/{script}/start|stop` 仍固定 501）
- [x] 日志/统计 SSE 等价增量推送（`stats_update` / 日志 `append` 事件）：Step 6 已落地（Binder 轮询等价实现：`pollScriptLogStream` / `pollScriptStatisticsStream`）
- [x] 现有 UI（`OasxArgsForm`/`TaskEditor`、`OasController`、日志页、统计页）改调 `OasApi`，替换旧自定义 RPC 与整表单保存：Step 4/5 已落地
- [x] 桌面 golden fixture 自动 diff（Step 7 已落地：`tools/golden_seed.py` + `tools/golden_diff.py` + `tools/golden_fixtures/oas_golden.json`，19 例对齐）

### Step 2/3（状态通道 + 审计遗留修复）— 2026-12-16

- **`:script` 侧**
  - `bootstrap._StateQueue` / `refresh_schedule` 只发布 `{schedule}` 帧（去掉旧的 `state:'running'` 字符串字段）。
  - runner-state：`android_host._mark_executing` 在 `Script.run()` 开始/结束时调用 `bootstrap._record_executing` 写入 `task/preset/pid`（原子写）；`_task_is_running` 改为 pid 存活判断（旧文件回落 30 分钟 TTL），删除 `[guard]` 调试日志与死分支。长任务不再因 30 分钟时效被误判，`:script` 被强杀后立即失效。
- **主进程状态机（WS 等价通道）**
  - 新增 `script/ScriptRegistry.kt`：每预设 `PresetState{state: OasScriptState, schedule}`，产出 `{"state":0..3}` / `{"schedule":{running,pending,waiting}}` 帧并支持监听。
  - 新增 `api/OasScriptApi.kt`：`startScript/stopScript/getState/getSchedule/stateFrame/scheduleFrame/addListener`（对应 `/{script}/start|stop` 与 WS 命令）。
  - `MonitorService`：启动引擎时清空旧 schedule 并置 `RUNNING`；`onState` 把 schedule 写入 `ScriptRegistry`；`onError` 置 `WARNING`；`finally/stop/onDestroy` 置 `INACTIVE`。
  - `ScriptSession`：删除 sticky snapshot 合并；`publishState` 仅转发本次 payload（`result` 一次性送达，不再随每条日志重复触发通知）；`update()` 不再逐条日志推帧；`notifyStateChanged()` 为空实现（状态归主进程）。
- **审计遗留 UI 修复**
  - `TaskScreen.TaskStatusRow` 勾选始终可点（由 `mutateSchedule` toast 说明运行中/提交中/批量中原因）；“运行中”徽标只在 `task.running` 时显示。
  - `OasController.parsePresets`、`HomeHeader.presetRunning`、`HomeScreen.isPresetRunning` 改用 `session.runningPreset`；`OasController.stop()` 同步清空 `runningPreset` 并把 registry 置 `INACTIVE`。
- **验证**：`tools/contract_test.py` 19 组通过；`:app:compileDebugKotlin` + `:app:compileDebugJavaWithJavac --offline` BUILD SUCCESSFUL。
- **仍待完成**：日志/统计 SSE 等价增量推送；现有 UI 控制器改调 `OasApi`/`ScriptRegistry`（Step 4/5）；`oas_router` 的 `start/stop` 保持 501（由主进程 `OasScriptApi` 实现）。

### Step 4/5（UI 改调 OasApi）— 2026-12-16

- **任务参数面板（`OasxArgsForm.kt` 重写）**
  - 数据源改为 `GET /{script}/{task}/args`（`OasApi.getScriptTask`），移除旧 `task_config` 的 `{value,schema}` 与整表单保存。
  - `OasArgsDraftModel`：草稿模式（dirty/invalid 按 `group.name` 记录），保存时只对改动字段逐个 `PUT /{script}/{task}/{group}/{arg}/value`；`scheduler` 组保存后由 `OasApi` 触发 `SchedulerBridge.refresh()`。
  - 按 `type` 分派控件：boolean / enum / multi_enum / date_time / time / time_delta / integer / number / string / multi_line；前端校验整数范围、`HH:mm:ss`、`DD HH:mm:ss`、`yyyy-MM-dd HH:mm:ss`。
  - 标题翻译对齐 OASX `.tr`：先原样查 labels，再把 `Next Run` 这类展示名转 snake_case（`next_run`）查 zh-CN 表；`description` 仍按 `*_help` 键翻译。
- **OasController**
  - `loadEditor` → `OasApi.getScriptTask`；新增 `saveEditorArgs(id, changes, run, onSaved)`；`importTaskJson` / `exportTaskJson` → `/config/task/import`、`/config/task/export`。
  - 历史日志 → `GET /logs/{script}` cursor 窗口（`openHistory` / `loadMoreHistory` 走 `older_cursor`，`historyHasOlder` 控制“加载更早的日志”）；移除按天选择与删除日志文件（桌面 OASX 无此接口）。
  - 错误日志 → `GET /logs/errors`、`GET /logs/errors/{id}`；图片经 `GET /logs/errors/{id}/images/{name}` 取回后落盘到 `cacheDir/error_images/<id>/` 供现有预览 UI 使用；删除仍用本地 RPC（OAS 暂无删除路由），删除后按契约重新拉列表。
  - 统计 → `GET /stats/{script}/dates`、`GET /stats/{script}?date=`，映射到现有 `StatsDayData/StatsTaskSummary` 模型。
- **HomeScreen 历史日志页**：改为 cursor 窗口视图（“日志窗口 / N 行 / 加载更早的日志”），移除日期下拉与删除按钮。
- **验证**
  - `tools/contract_test.py` → 20 组通过（新增各类型 `PUT value` 往返：date_time/enum/time/time_delta/integer/multi_enum 及 400 错误）。
  - `:app:compileDebugKotlin --offline`、`:app:assembleRelease --offline` 成功。
  - 真机（192.168.66.33:5555，PHB110）覆盖安装 `app-release.apk`（保留原数据）实测：参数面板加载/编辑优先级 2→3/保存/回读成功；历史日志窗口 500 行 + 加载更早；错误页空态正常；统计页数据正常；无崩溃日志。
- **仍待完成**：任务页 `setEnabled/quickRun/quickWait/setNextRun/bulkQuickSchedule` 与预设管理（`preset_bundle`/`create_preset` 等）仍走旧自定义 RPC，下一步迁移到契约接口；日志/统计 SSE 等价增量推送；桌面 golden fixture 自动 diff。

### Step 5b（任务页调度 + 预设管理改调 OasApi）— 2026-12-16

- **任务调度写操作**（`OasController.setEnabled / quickRun / quickWait / setNextRun / bulkQuickSchedule`）
  - `setEnabled` → `PUT /{script}/{task}/scheduler/enable/value`（boolean）
  - `setNextRun` → `PUT .../scheduler/next_run/value`（date_time）
  - `quickRun` → `PUT .../scheduler/next_run/value`，目标时间 `now - 1 天`（对齐 OASX `quickScheduleTask(runNow: true)`）
  - `quickWait` → `PUT /{script}/{task}/sync_next_run?target_dt=`（空目标，服务端 `task_delay` 计算下次运行，对齐 OASX `quickScheduleTask(runNow: false)`）
  - `bulkQuickSchedule` → 对启用且可调度的任务快照逐个执行上述契约写入
  - 写入后通过本地 `preset_bundle` 适配器重读 dashboard 刷新列表（契约无 dashboard 路由；OASX 由 WS schedule 帧推导）
- **预设管理**（`selectPreset` 仍为本地切换 + 读 bundle）
  - `createPreset`：导入 JSON → `POST /config/import`；从已有预设复制 → `POST /config_copy?file=&template=<source>`；默认模板 → `POST /config_copy?file=&template=template`
  - `renamePreset` → `PUT /config?old_name=&new_name=`，随后读取新名称 bundle
  - `deletePreset` → `DELETE /config?name=`，随后从 `GET /config_list` 选剩余预设
  - `exportPreset` → `GET /config/export?name=`
- **验证**
  - `tools/contract_test.py` → **21 组通过**（新增任务调度组：enable 开/关、next_run 写读、`sync_next_run?target_dt=` 空目标）
  - `:app:compileDebugKotlin --offline`、`:app:assembleRelease --offline` 成功
  - 真机（192.168.66.33:5555，PHB110）实测：
    - 任务页“置为等待”→ 日志 `[demon_encounter.scheduler.next_run] 2026-12-17 ...`，列表刷新且该任务移到明天；
    - 取消勾选任务 → 日志 `Set arg CDB.wanted_quests.scheduler.enable.False`，列表刷新；
    - 新建配置 `oas1`（默认模板）成功并自动切到新预设；删除 `oas1` 成功，剩余预设恢复为 2 个；全程无崩溃。
- **仍待完成**：桌面 golden fixture 自动 diff；`bootstrap.py` 中已无 UI 调用的旧写接口（set_task_* / quick_* / *_preset）与 `preset_bundle` 读适配器待后续清理或替换为 WS 调度帧驱动模型；`EngineActivity` 调试页仍用 `task_config/save_task_config`。

### Step 6（日志/统计 SSE 等价增量推送）— 2026-12-16

- **后端（`oas_router.py`）**
  - `GET /logs/{script}/stream`：`_logs_stream_poll(script_name, query)`，复用 `log_service` 的 live 辅助（`_validate_limits` / `_build_live_state` / `encode_cursor` / `_read_live_append` / `_today_file_name` / `_complete_line_offset` / `_heartbeat_payload`），每次带 `cursor?`、`limit_lines`、`limit_bytes` 返回 `{events:[{event,data}], cursor}`，事件 `ready / append / rotate / heartbeat / error` 与桌面 SSE 同名同字段；错误以 `error` 事件返回 `{code, message}`。
  - `GET /stats/{script}/stream`：`_stats_stream_poll(script_name, query)` + `_stats_stream_state`；首次或 `reset=1` 返回 `snapshot`（`build_stats`），后续仅当日志签名 `_today_log_signature` 变化时返回 `update`（`_build_update_payload`）；非今日 400 `"Only today's date supports SSE stream"`、缺 date 422。
  - 路由正则 `_LOGS_STREAM_RE` / `_STATS_STREAM_RE` 排在 window/dates 之前，避免被通配吞掉。
- **Kotlin 契约层**
  - `OasModels.kt`：`OasStreamEvent`、`OasLogStreamPoll`、`OasStatsStreamPoll`。
  - `OasApi.kt`：`pollScriptLogStream(scriptName, cursor?, limitLines, limitBytes)`、`pollScriptStatisticsStream(scriptName, dateKey, reset)`、`parseStreamEvents`。
- **OasController**
  - 日志流：`openHistory()` 载入窗口后置 `historyLiveCursor = window.liveCursor`、`historyLineKeys` 去重集，并在独立 `logStreamExecutor` 启动 1s 轮询；`ready/heartbeat/rotate` 更新 cursor，`append` 按 `file:line:offset` 去重追加（上限 2000 行），`error` 记录 `historyStreamError` 并清空 cursor 让下次轮询重新定位；`loadMoreHistory()` 向上翻页同样去重；`stopHistoryStream()` / 预设切换 / `dispose()` 均递增 token 停止循环。
  - 统计流：`loadStats` 选中的是今天时在独立 `statsStreamExecutor` 启动 2s 轮询（首帧 `reset=1` 取 `snapshot`，之后 `update` 按 OASX `applyUpdate` 语义合并 `changed_tasks` / `removed_tasks` 与总计时长/次数/战斗数）；`statsLive` 驱动“实时”指示；切日期、离开页面、预设切换、跨天或 `dispose()` 停止。
- **UI 接线**
  - `HomeScreen.LogCenterPanel`：`LaunchedEffect(logTab)` 在历史页调用 `openHistory()`、离开时 `stopHistoryStream()`；`DisposableEffect` 在页面销毁时停止；`HistoryLogPanel` 头部显示“日志窗口 · 实时追加”/流错误，新行到达且处于底部时自动跟随滚动。
  - `StatisticsScreen`：`DisposableEffect` 离开页面停止统计流；`StatsDateRow` 的实时点改由 `controller.statsLive` 驱动（`实时/离线`）。
- **验证**
  - `tools/contract_test.py` → **23 组通过**（新增 `GET /logs/{script}/stream (poll events)`：`ready` → 追加一行 → `append` 且 `cursor == next_cursor` → 无新行；非法 cursor 返回 `error` 事件。新增 `GET /stats/{script}/stream (poll events)`：`reset=1` 得 `snapshot` → 无变化空事件 → 追加日志后仍返回事件列表 → 非今日 400、缺 date 422）。
  - `:app:compileDebugKotlin --offline`、`:app:assembleRelease --offline` 成功；真机（192.168.66.33:5555，PHB110）覆盖安装 `app-release.apk`：历史页显示“日志窗口 · 实时追加 / 500 行”并正常渲染窗口；统计页选中“今天”后右上角显示绿色“实时”点，数据与昨日对比轨正常；页面切换无崩溃。
- **仍待完成**：桌面 golden fixture 自动 diff；清理 `bootstrap.py` 旧写接口与 `preset_bundle` 读适配器（改由 WS 调度帧驱动模型）；`EngineActivity` 调试页仍用 `task_config/save_task_config`。

### Step 7（桌面 golden fixture 自动 diff + 日志单写修复）— 2026-12-16

- **桌面 golden fixture 自动 diff**
  - 新增 `tools/golden_seed.py`：在临时目录解压 `app/src/main/assets/runtime/oas-runtime.zip`，补齐 `runtime-manifest.json`（与 `TaskEngine.ensureLocked` 一致），写入确定性日志（今日 30 行 + 昨日 1 行）与 `log/error/android_1700000000000/{log.txt,shot.png}`，再用 Android 引擎生成 `config/android.json` + `config/template.json`；提供 19 个用例（script_menu / config_list / config_new_name / config_all / 导出与任务 JSON / args / logs window 与 older 游标 / errors / stats / 4 个错误用例）及 `normalize`（今日日期 → `{{today}}`、`modified_time` → `{{modified_time}}`、丢弃 pydantic `url`）。
  - 新增 `tools/golden_diff.py`：
    - `--update`：以子进程 cwd=种子根运行桌面 OAS FastAPI 路由（`script_app/stats_app/log_app`，ASGI 直接调用，无需 httpx；`os.chdir(root)` 抵消 `module/logger.py` 导入时的 chdir），把 `{status, body}` 写入 `tools/golden_fixtures/oas_golden.json`（导出成功时保留原始文本；4xx 取 `detail`）。
    - 默认：重新种子化后逐例调用 `bootstrap.oas_call` 对比 fixture，递归比较（int/float 等价）；`{{cursor:case.field}}` 引用前序用例响应字段。
  - diff 暴露并修复的差异：桌面 `log_router.py` 的 `Query(ge=, le=)` 校验返回 FastAPI 422 loc list；`oas_router.py` 用 `_int_query(query, key, default, ge=, le=)` 替换 `_as_int`，对 `logs window`（`limit_lines`/`limit_bytes`）、`logs/errors`（`limit`）、错误详情（`limit_bytes`）、`logs stream`（`limit_lines`/`limit_bytes`）输出同结构 422（`int_parsing` / `greater_than_equal` / `less_than_equal`，含 `ctx`）。
- **日志双写与 `:config` 进程日志污染修复**
  - `bootstrap.initialize()`：移除 `module.logger.logger` 上所有 `logging.FileHandler`/`RichFileHandler` 并关闭，只保留 `AndroidLog` 单写者；替换 `module.logger.set_file_logger` 与 `logger.set_file_logger` 为 `_android_set_file_logger`（清理残留 FileHandler、同步 `logger.log_file`、按需 `cleanup_logs`），`Script.loop()` 的轮转调用不再新增文件 handler。
  - 规则行（`═/─`）只由 `_android_hr` 经 `_append_daily_log` 写入一次；移除 `RichFileHandler` 后 `module.logger.print()` 只落到 console `RichHandler`，不再写文件。
  - 新增 `_preset_activated` 门闸：`:config` 进程未激活预设时 `_append_daily_log` 直接返回，避免配置进程日志污染预设日志；`:script` 进程 `_activate_preset_locked` 激活预设后开始写入。
  - `AndroidLog.emit` 每条记录同步 `logger.log_file = <root>/log/<date>_<preset>.txt`；`android_host._error_root()` 改为 `Path(str(logger.log_file)).parent / 'error'`，错误现场元数据写回 `log/error/`。
  - `_rich_tag` 补齐闭合标签 `[/bold]` 等剥离。
  - `tools/contract_test.py`：解压后复制 `assets/runtime/manifest.json` → `runtime-manifest.json`（与真机一致）；新增 `single log writer + preset log gate` 组（`:config` 探针不落入预设日志、`:script` 激活后每条记录只写 1 次、`set_file_logger` 后无 FileHandler）。
- **验证**
  - `tools/golden_diff.py` → `GOLDEN DIFF PASSED: 19 cases match desktop OAS fixtures`
  - `tools/contract_test.py` → **24 组通过**
  - `:app:assembleRelease --offline` 成功；真机（192.168.66.33:5555，PHB110）覆盖安装后启动 CDB-HJ 预设运行「结界蹭卡」：历史页显示“日志窗口 · 实时追加 / 536 行”，每条日志只出现一次（修复前为 AndroidLog + RichFileHandler 两份格式交替重复）；统计页显示“今天 / 实时 / 1m 4s / 3 任务”，无重复任务行；停止任务后 `:script` 进程退出。
- **仍待完成**：清理 `bootstrap.py` 中已无 UI 调用的旧写接口（`set_task_*` / `quick_*` / `*_preset` / `task_config` / `save_task_config`）与 `preset_bundle` 读适配器（`OasController` dashboard、`FloatingOverlayController` 仍读它；改为 WS 调度帧驱动 `ScriptRegistry` 模型）；`EngineActivity` 调试页改走 `OasApi` / `oas_call` 契约接口。

### Step 8（旧 RPC 清理 + 调度帧驱动任务页模型 + 退役调试页）— 2026-12-16

- **后端 `bootstrap.py` 清理**（删除已无 UI 调用的自定义 RPC，写路径全部归契约路由）
  - 删除：`preset_bundle`、`create_preset`、`rename_preset`、`delete_preset`、`export_preset`、`import_task_json`、`export_task_json`、`task_config`、`_task_config`、`_dashboard`、`set_task_enabled`、`set_task_next_run`、`quick_run_task`、`quick_wait_task`、`bulk_quick_schedule`、`_same_moment`、`save_task_config`、`_save_task_config`、`_served_file` / `_persist_served` / `_load_served` / `_served_scheduler`、`log_dates`、`read_log`、`delete_log`、`list_error_logs`、`_error_log_dir`、`get_error_log`、`stats_dates`、`stats_day`。
  - 保留/调整本地读适配（供任务页模型与预设列表，非契约路由）：
    - `list_presets(selected=None)`：返回 `[{name,active,running,preview{type,id,title,time}}]`（原无参版本扩展为可按 `selected` 指定当前预设）。
    - `task_catalog()`：`catalog()` 静态元数据 + `ConfigMenu().menu` 分组顺序（`groupId` / `groupLabel` 取 `labels()` 翻译 / `menuOrder = groupOrder*1000 + taskOrder`）+ `hasScheduler = _has_scheduler_field(configKey)`，按 `menuOrder` 排序输出（对齐桌面 `GET /script_menu` 的菜单分组）。
    - `set_active_config(name)` 返回改为 `{"active": name}`（不再拼 `preset_bundle`）。
    - 仍保留：`schedule_view(preset)`（`settings.task=None; settings.update_scheduler(); settings.get_schedule_data()`，与桌面 WS `{schedule}` 帧同形）、`catalog`、`labels`、`oas_call`、`delete_error_log`、`income_*`、`config` 等。
- **前端任务页模型改由「目录元数据 + 调度帧」驱动（对齐 OASX `ScriptModel`）**
  - 新增 `engine/TaskDashboard.kt`：`rows(catalogRaw, frameRaw, runActive)` — `ScriptSnapshot.parse(frameRaw)` 得到 `runningTask/pending/waiting/times`，`enabled = id ∈ {runningTask} ∪ pending ∪ waiting`（OASX `enabledTaskNamesFor`），`nextRun = times[id]`，`running = runActive && id == runningTask`；其余字段（`label/runnable/deferred/hasScheduler/groupId/groupLabel`）取自 `task_catalog`。
  - `OasController`：删除 `applyScheduleSnapshot` 与 `presetBundle`；新增 `taskCatalog()`（控制器级缓存，仅随运行时包变化）、`scheduleFrame(preset)`（本预设运行中且 live 非空 → `session.scheduleSnapshot`；否则 `engine.call("schedule_view", preset)`）、`dashboardRaw(preset)`、`loadPresetBundle(preset)`（`{active,presets:list_presets,dashboard:rows}` 组装，取代旧后端 `preset_bundle`）。`refresh()` 直接 `parseTasks(dashboardRaw(preset), preset)`，预设 `active` 由 `it.name == owner` 计算；`selectPreset/createPreset/renamePreset/deletePreset` 改调 `loadPresetBundle`。
  - `FloatingOverlayController`：`loadTasksAsync` 改调 `overlayDashboard`（同一「目录 + 调度帧」逻辑，运行中 live / 空闲 `schedule_view`）+ `list_presets`；`quickScheduleTask` 改走 `OasApi`：`runNow` → `putScriptArg(preset, task, "scheduler", "next_run", "date_time", now-1d)`，否则 `syncScriptTaskNextRun(preset, task, "")`，完成后重算 `overlayDashboard` 刷新。
  - `ConfigEngineClient`：移除 `SCHEDULE_METHODS` 及其调用后的 `SchedulerBridge.refresh()`（调度写入已由 `OasApi.putScriptArg` / `syncScriptTaskNextRun` 自行触发刷新）。
- **退役调试页**
  - 删除 `EngineActivity.java`、`engine/ConfigForm.java`（原走 `catalog/labels/task_config/save_task_config`）；`AndroidManifest.xml` 移除 `.EngineActivity`；`ToolsActivity` 移除「全部任务与完整配置」入口。
- **验证**
  - `tools/contract_test.py` → **25 组通过**（新增 `local task_catalog / schedule_view / list_presets`：`Orochi` runnable/hasScheduler/分组非空、`Script` 无 scheduler；`schedule_view('android')` 键为 `running/pending/waiting` 且禁用任务不在队列、启用后入队有 `next_run`、再禁用移除；`list_presets('android')` 的 `active` 与 `preview` 字段）。
  - 跨天健壮性（复跑 golden diff 时跨过午夜暴露）：`tools/golden_seed.py` 的 `normalize` 增加 `{{yesterday}}`，并新增 `_normalize_cursor` / `_denormalize_cursor` 对游标 base64 载荷内的日志文件名日期做归一化/还原（保持后端原编码字节不变）；重生成 `tools/golden_fixtures/oas_golden.json` 后 `tools/golden_diff.py` → `GOLDEN DIFF PASSED: 19 cases match desktop OAS fixtures`（fixture 不再绑定生成当天日期）。
  - `:app:compileDebugKotlin :app:compileDebugJavaWithJavac --offline`、`:app:assembleRelease --offline` 成功；真机（192.168.66.33:5555，PHB110）覆盖安装 `app-release.apk` 实测：
    - 任务页：CDB 预设启用 0；切到 CDB-HJ 显示 3 项（探索 21:12 逾期 / 个人突破 22:39 / 结界蹭卡 22:52）；
    - 「立即运行」探索 → 时间变 `23:15` 且排首位（逾期排最前）；「置为等待」个人突破 → 时间变 `23:18` 并排到末尾；
    - 总览页：「下一个 23:15 探索」「共 58 项 · 已启用 3」，分组 脚本 3 / 御魂副本 6 / 日常任务 13 / 肝帝专属 8 / 阴阳寮 9 / 每周任务 6 / 限时活动 13；展开御魂副本勾选八岐大蛇 → 「已启用 4」「下一个 00:00 八岐大蛇」、`content-desc` 变「禁用 八岐大蛇」，取消后恢复「已启用 3」；
    - 全部预设页显示 CDB / CDB-HJ；「新增脚本预设」→ `oas1`（默认模板）创建并自动切换，「全部 3」，总览「下一个 00:00 重启」「共 58 项 · 已启用 1」，无错误日志。
    - 脚本列表页显示 CDB（结界蹭卡 04:56）/ CDB-HJ（探索）/ oas1（重启，高亮）；oas1 三点菜单（进入工作台/重命名/导出配置/删除/设备与游戏/游戏设置/脚本与调度）→「删除」→ 确认弹窗「确定要删除预设 "oas1" 吗？」→ 成功，toast「已删除预设：oas1」，列表恢复 CDB / CDB-HJ 且 CDB 自动选中；崩溃缓冲区无新增记录（仅 22:50 旧包记录）。
- **仍待完成**：`delete_error_log` / `income_*` / `labels` / `catalog` 仍为本地 RPC（桌面无对应删除路由，是否继续对齐可另议）。`docs/独立进程架构设计.md` 中 `EngineActivity` 与 `_served_scheduler` 的过时描述已同步更新。

### Step 9（遗留 RPC 定案：错误日志删除与收益面板纳入信封）— 2026-12-17

按定案处理 Step 8 遗留：1 选 b（收益保留功能、迁到 `/android/income/*` 并补测试）、2 选 b（补 `DELETE /logs/errors*` 扩展路由）、3 保持（`labels` 本地资源接口）、4 留作内部 helper（`catalog`）。

- **错误日志删除走契约信封**（🧩 安卓扩展路由，桌面 OAS/OASX 只有 list/detail/image）
  - `oas_router.py`：新增 `_logs_error_delete(error_id | None)`；`DELETE /logs/errors/{error_id}` 复用 `log_service._get_error_info` 校验 id（非法 400 `LOG_ERROR_ID_INVALID`、不存在 404 `LOG_ERROR_NOT_FOUND`），删除后返回剩余 `ErrorLogListResponse`；`DELETE /logs/errors` 清空全部错误目录后返回列表。
  - `bootstrap.py`：删除已无调用的 `delete_error_log` / `_error_log_dir` / `list_error_logs`。
  - `OasApi.kt`：新增 `deleteScriptErrorLog(errorId?)`（`DELETE /logs/errors/{id}` 或 `DELETE /logs/errors`）。
  - `OasController.deleteErrorLog` 改调 `oasApi.deleteScriptErrorLog(id)`，直接用返回列表刷新（省掉一次 `GET /logs/errors`）。
- **收益面板纳入统一信封**（🧩 安卓自研扩展，OAS/OASX 均无此功能）
  - `oas_router.py`：新增 `/android/income/{script}/dates`（GET）、`/day?date=YYYY-MM-DD`（GET，日期非法 422）、`/history?days=1..3650`（GET，`_int_query` 422）、`/days?date=`（DELETE，支持逗号分隔/空=全部，日期非法 422）；内部仍调 `bootstrap.income_*`。
  - `OasApi.kt`：新增 `getIncomeDates` / `getIncomeDay` / `getIncomeHistory` / `deleteIncomeDays`（返回 `JSONObject`，Android 扩展）。
  - `OasController.loadIncome` / `deleteIncome` 改走 `oasApi.*`，不再 `engine().call("income_*")`。
- **`labels` 保持本地 RPC**（前端静态文案资源，非契约）；**`catalog` 标注为内部 helper**（仅 `task_catalog` 复用，不再作为 RPC）。
- **验证**
  - `tools/contract_test.py` → **27 组通过**（新增 `DELETE /logs/errors* (android extension)`：单条删除后返回列表不含该条且目录消失、`missing` 404、清空后列表为空；新增 `android income routes (/android/income/*)`：以桩 `module.log_income` 验证 dates/day/history/delete 往返及 422）。
  - `tools/golden_diff.py` → `GOLDEN DIFF PASSED: 19 cases match desktop OAS fixtures`（既有 19 例不受扩展路由影响）。
  - `:app:compileDebugKotlin :app:compileDebugJavaWithJavac --offline`、`:app:assembleRelease --offline` 成功；真机（192.168.66.33:5555，PHB110）覆盖安装 `app-release.apk` 启动正常、崩溃缓冲区无新增记录。
- **发现的两个既有缺口（非本次改动引入，待决定）**
  - 运行时包 `app/src/main/assets/runtime/oas-runtime.zip`（及 `dist/update/oas-runtime.zip`）**不含 `module/log_income.py`**，因此真机上 `income_*` 一直抛 `ImportError`（旧本地 RPC 与新路由同）；`contract_test` 以桩模块覆盖路由契约。
  - `IncomePanel`（`IncomeScreen.kt`）**没有任何导航入口**被引用，收益页面目前不可达；OASX 也无收益面板。

### Step 10（资产/收益面板对齐 OASX：`/income/*` 契约路由 + 运行时重建 + 资产页）— 2026-12-17

桌面 OAS 补齐 `module/log_income.py` + `module/server/income_router.py`（`/income`），OASX 补齐 `HomeIncomeController` + `income_panel.dart` + `income_trend_section.dart` + 16 张图标；本轮把安卓从「🧩 自研 `/android/income/*`」切回桌面真实契约并 1:1 移植前端。

- **运行时包重建**：`tools/export-runtime.py --source <OAS>`（`sourceCommit 2f357ec`，branch fix-jp，dirty=true）→ 3724 文件，新 `app/src/main/assets/runtime/oas-runtime.zip` 含 `module/log_income.py`、`module/server/income_router.py`、`tasks/DailyTrifles/income/*.png`（zip 本身被 `.gitignore` 忽略，随 `manifest.json`/`source.json` 更新）。
- **后端路由对齐桌面**（`oas_router.py`）
  - 删除 `/android/income/*` 扩展；新增 `GET /income/{script}/dates`、`GET /income/{script}/history?days=&end=`、`GET /income/{script}?date=`、`DELETE /income/{script}/{date}`、`DELETE /income/{script}?dates=`，内部 `_income_module()` 调 `module.log_income` 并设置 `INCOME_LOG_DIR=<root>/log`、`INCOME_STORE_DIR=<root>/log/income`。
  - 错误结构对齐：非法日期 422 `Invalid date format, expected YYYY-MM-DD`；无快照 404 `No income snapshot on {date}`；删除无记录 404 `No income record on {date}`；缺 `date` 的 422 payload 补 `input: None`（`_required` 与 stats 两处），与 FastAPI 缺参结构一致。
  - `bootstrap.py`：删除 `_income_mod` / `income_dates` / `income_day` / `income_history` / `income_delete`；兼容新 OAS：`_normalize_android_device` 用 `getattr(..., 'auto_checkin_big_god', None)`（任务已删）、`labels()` 用 `_flatten_labels` 递归扁平化新嵌套 `assets/i18n/zh-CN.json`。
- **Kotlin 对齐 OASX**
  - `OasModels.kt`：`OasIncomeDates`、`OasIncomeItem(name,value,delta)`（`isUnread = value < 0`）、`OasIncomeDay`、`OasIncomeRecord`、`OasIncomeHistory`、`OasIncomeTrendPoint`；`OasApi.kt`：`getScriptIncomeDates` / `getScriptIncomeDay`（404→`null`）/ `getScriptIncomeHistory(days=7, endDate=)`。
  - `OasController.kt`：按 `HomeIncomeController` 重写状态机（`incomeDates/incomeSelectedDate/incomeDay/incomeError` + `incomeTrendField/History/Loading/Error` 分离；`loadIncome(preferredDate)`、`selectIncomeDate`、`loadIncomeDay`、`loadIncomeTrend`、`toggleIncomeTrend`、`collapseIncomeTrend`、`retryIncomeTrend`、`refreshIncome`、`leaveIncome`；`incomeBoundScript` 实现「重绑同脚本保留趋势、切脚本重置」；请求序号失效旧响应）。
  - `IncomeScreen.kt` 整文件按 `income_panel.dart` + `income_trend_section.dart` 重写：空态（请选择脚本/加载/失败+重试/无记录）、日期 chip 栏（最多 3 个，选中项不在前 3 置首；今天 chip「今天 · MM-DD」；>3 个「更多」下拉；刷新按钮含 loading 圈）、2dp 进度条、`_MetaLine`、核心 4 项（`gold/jade/ap/mystery_amulet`，列数 <236dp 为 1 否则 2，gap 7）+ 其他资源（26dp 图标，趋势块在该卡片行下方展开）、页脚、趋势块（标题/收起、副标题、最新/近 7 天变化、Canvas 折线图 150dp + 点击 tooltip、每日明细降序）、16 个中文资源名。
  - 补齐 `res/drawable/ic_income_*.png` 至 16 个（从 OASX `assets/images/income/` 复制）。
  - `HomeScreen.kt`：`ScreenPage.INCOME("资产")`；窄屏 5 页签（任务/总览/日志/统计/资产，第 5 页 `IncomePanel`）；宽屏右栏 3 项（日志/统计/资产）。
- **测试与验证**
  - `tools/contract_test.py` → **27 组通过**（收益组改用新运行时真实 `module.log_income`：写入 `log/income/android.jsonl` 两天，验证 dates/day 基线差/422/404 文案/history 窗口/DELETE 单日与 `?dates=` 剩余数）。
  - `tools/golden_seed.py` + `tools/golden_diff.py` → **28 例 PASSED**（新增 9 例：`income_dates`、`income_day`、`income_history`、`income_delete_day`、`income_delete_missing`、`income_delete_records`、`error_income_bad_date`、`error_income_missing_date`、`error_income_bad_days`；`_desktop_generate` 直调 `module.server.income_router.income_app`）。
  - `:app:compileDebugKotlin :app:compileDebugJavaWithJavac --offline`、`:app:assembleRelease --offline` 成功；真机（192.168.66.33:5555，PHB110）覆盖安装验证（临时置 `isDebuggable` 以 `run-as` 写入样例 `log/income/CDB.jsonl`，验证后已恢复 build 配置并清除样例数据）：
    - 无数据：空态「这一天还没有资产记录」+「重试」；切换 CDB/CDB-HJ 正常。
    - 有 4 天样例数据：日期 chip（`今天 · 12-17`/12-16/12-15 + 「更多」下拉含 12-14）、`采集于 12-17 12:00 · 对比 12-16`、核心 4 卡（1475万 +25万 等）、其他资源 12 项、`樱饼 未读取 —`、页脚文案；
    - 点金币展开趋势（近 7 天 · 12-11~12-17 · 有记录 4 天、最新 1475万、近 7 天变化 +75万、折线图 + 点击 tooltip `12-16 1450万`、每日明细 12-16/12-15/12-14 降序及差值）、点其他资源卡趋势出现在该行下方；选 12-14 时 chip 置首且 `对比 暂无对比基准`、差值全 `—`；刷新保持趋势展开；切脚本趋势收起并回到今天；全程无崩溃。
  - 未验证：宽屏右栏「资产」布局仅代码接入（真机未旋转出宽屏断点）。
- **遗留**：桌面 `DELETE /income/*` 路由已对齐但 OASX 新版面板无删除 UI，安卓同样不提供删除入口；`oas_router._androidize_config_data` 仍保留 `auto_checkin_big_god` 数据层容错（无害）。

### Step 11（同日多次执行更新差值：日汇总追加快照 + `baseline_collected_at` + 基准文案）— 2026-12-17

桌面 OAS/OASX 更新：`module/log_income.py` 改为每次执行向 `log/income/<配置名>.jsonl` 追加一条快照（同日多条），`build_income_report` 取当天最后一条并与时间早于它的最近一条快照（`find_income_previous`，可同日）做差，新增 `baseline_collected_at`；`tasks/DailyTrifles/script_task.py` 同步用 `find_income_previous` 写日志差值并改进收益读取（滚动重读覆盖/保留已读值）。OASX `ScriptIncomeDay.baselineCollectedAt` + `_MetaLine._baselineLabel` + 新页脚文案。

- **运行时包重建**：`tools/export-runtime.py --source D:/PythonProgram/OnmyojiAutoScript` → 3724 文件（`archiveSha256 0a3e9f9d…`），同步 `module/log_income.py`（`_store_records`/`find_income_previous`/追加写）、`module/server/income_router.py`（`baseline_collected_at`）、`tasks/DailyTrifles/{script_task,assets}.py` 等 8 个变更文件。
- **安卓代码**：
  - `OasModels.kt`：`OasIncomeDay` 增加 `baselineCollectedAt`（解析 `baseline_collected_at`）。
  - `IncomeScreen.kt`：新增 `formatIncomeTimeOfDay`（`HH:mm`）与 `incomeBaselineLabel`：同日 → `同日上次 HH:mm`（无时间只显示 `同日上次`）；跨日有时间 → `MM-DD HH:mm`；跨日无时间 → `MM-DD`；无基准 → `暂无对比基准`；页脚改为 `差值对比上一次执行快照（同日多次执行时对比同日上次）；未读取项显示「未读取」，不按 0 计算。`
  - `oas_router.py` `/income/{script}?date=` 直接透传 `build_income_report`，随新运行时自动返回 `baseline_collected_at` 与同日基准（无需改路由）。
- **测试与验证**：
  - `tools/contract_test.py` → **27 组通过**（收益组改为 4 条快照：01-04 08:00 / 01-05 12:00 / 01-06 09:00 / 01-06 18:30，断言同日 `baseline_date == date` 与 `baseline_collected_at`、跨日基准、首日无基准 delta 全 null、history 当日值取最后一条、`DELETE ?dates=` 后 remaining=2、空 `dates` 清空全部）。
  - `tools/golden_seed.py` 增加同日两条快照与 `income_day_cross_day`、`income_day_first`、`income_delete_all` 用例并 `--update` 重生成 fixture → `golden_diff.py` **31 例 PASSED**。
  - `:app:assembleRelease --offline` 成功；真机（PHB110）验证（临时 debuggable 写入含同日两次快照的样例，验证后恢复配置并清数据、重装正式包）：今天 `采集于 12-17 12:30 · 对比 同日上次 09:00`、12-16 `对比 12-15 08:00`、12-15 `对比 暂无对比基准` 且差值全 `—`、页脚新文案、`未读取` 正常，无崩溃。

### Step 12（翻译项：运行时翻译表同步 OAS 单源 i18n + 覆盖审计）— 2026-12-17

OAS `5d73a2c6 refactor(i18n)`：翻译改为后端单源 `assets/i18n/zh-CN.json`（按任务分组）下发，移除 `PUT /home/chinese_translate` 与 `module/config/i18n/zh-CN.json`，新增 `dev_tools/i18n_audit.py`（审计 task/group/field/help/enum 缺译，当前 1115/1115 无缺失）。同时 Hunt 新增 4 个麒麟预设字段（`kirin_{fire,wind,water,lightning}_group_team`）及译文，旧运行时包缺这 4 个 key，真机上麒麟任务配置显示原始字段名。

- **运行时包重建**：`tools/export-runtime.py --source D:/PythonProgram/OnmyojiAutoScript` → 3724 文件（`sourceCommit 5d73a2c`，`archiveSha256 e681a9ed…`），同步 `assets/i18n/zh-CN.json`（新增 4 个 `kirin_*_group_team`、更新 `switch_group_team_help`）与 `tasks/Hunt/{config,script_task}.py` 等 6 个变更文件。
- **安卓翻译链路**：`bootstrap.labels()` 已按「`task_titles` + `oasx_labels` 静态文案 → 运行时 `assets/i18n/zh-CN.json` 递归扁平化」合并（后者覆盖前者），与 OAS 单源一致；`module/config/i18n/zh-CN.json` 不存在时自动跳过（兼容旧运行时）。
- **防回归**：`tools/contract_test.py` 新增 `task translations (runtime zh-CN coverage)` 组：遍历 `/script_menu` 全部 58 个任务的 `/android/{task}/args`，收集 group/字段名/description/enumEnum，断言非中文 key 全部能在 `labels()` 找到译文；当前 **28 组通过**、0 缺失。
- **验证**：`golden_diff.py` 重生成 fixture 后 **31 例 PASSED**（运行时含新 Hunt 字段，`config_export_android` 随之更新）；`assembleRelease` 成功并真机覆盖安装验证。

### Step 13（通知栏任务结果中文化：任务名 + 状态 + 错误类型）— 2026-12-17

问题：任务结束时通知栏显示 `OASA · 任务完成` / `Orochi：finished · TaskEnd`——任务 ID 与状态/异常名都是英文（`android_host._handle_task_exception` 的结果帧 `task=command`，`MonitorService.handleResult` 直接拼接 `status` 与 `error`）。

- **Python 侧**：
  - `bootstrap.py`：`labels()` 增加进程内缓存；新增 `task_label(name)`——按 `labels()` 同一合并表（`task_titles` → `oasx_labels` → 运行时 `assets/i18n/zh-CN.json` 扁平化）把任务 ID 映射为中文名（与任务列表一致，如 `Orochi → 八岐大蛇`、`DailyTrifles → 每日琐事`）；`_write_runner_state` 增写 `label`（`state/runner-state.json`，供主进程读取，不改变调度帧契约）。
  - `android_host.py`：`_emit_result` 在结果帧补 `taskLabel`（保留 `task` 英文 ID 供兼容/记录）；`_write_error_meta` 的 `taskLabel` 同步中文。
- **Java 侧（`MonitorService.java`）**：
  - `handleResult`：优先取 `taskLabel`（缺失才回退 `task`）；`detail` 不再出现英文状态：`finished → 任务完成`、`failed → 任务失败`、`game_stuck → 画面卡死`、`takeover → 需要人工处理`、`fatal → 脚本错误`、`game_bug → 游戏异常`、`page_unknown → 页面无法识别`、`cancelled → 已停止`；异常类型名映射中文（`TaskEnd/GameStuckError/GameNotRunningError/...`）；`finished` 不再附带 `TaskEnd`；`restarting` 提示改「已转重启」；`persistOutcome` 与 `finally` 兜底文案同步中文。
  - `lastKnownTask()`：卡死提示「最后状态」优先读 `state/runner-state.json` 的 `label`（调度帧仍保持桌面 `running/pending/waiting` 契约不变）。
- **Kotlin 侧（`HomeScreen.kt`）**：新增 `resultStatusText`（覆盖 `stuck/game_stuck/takeover/fatal/game_bug/page_unknown/restarting`），`resultText` 与 `runs[]` 状态统一中文。
- **测试与验证**：`tools/contract_test.py` 在 runner-state 组断言 `task_label('Orochi')` 为中文且与 `runner-state.json.label` 一致、未知任务原样返回 → **28 组通过**；`golden_diff.py` **31 例 PASSED**；`:app:compileDebugKotlin :app:compileDebugJavaWithJavac --offline`、`:app:assembleRelease --offline` 成功；真机（PHB110）覆盖安装启动正常（当前 Shizuku 未连接，实际任务完成通知待用户运行任务确认）。

### Step 14（错误日志页恢复失败任务名 + 原因：meta.json 经安卓扩展路由透出）— 2026-12-17

问题：错误日志页切到桌面 `/logs/errors` 契约后，桌面 `ErrorLogItem` / `ErrorDetailResponse` 只含目录、时间、图片数，不含 `meta.json` 的 `task/taskLabel/summary`；`OasController.toErrorLogItem` 只能把配置名当标题（`taskLabel = scriptName`）、`summary = ""`，列表/详情/Markdown 导出都看不到失败任务名与原因。

- **后端**：
  - `android_host._write_error_meta`：新增 `_error_summary(error)`——异常消息为空时回落中文异常标签（`GameStuckError→画面卡死`、`ScriptError→脚本错误`、`RequestHumanTakeover→需要人工处理` 等），不再写出空摘要。
  - `oas_router.py`：新增 🧩 安卓扩展路由 `GET /android/logs/errors/meta`（`_logs_error_meta()`）：扫描 `log/error/*/meta.json`，按错误目录 id 返回 `{items: {id: {id, task, taskLabel, summary, errorType, message, config, timeText, finishedAt, imageCount}}}`；旧 meta 里 `taskLabel == task`（英文 ID）时用 `bootstrap.task_label(task)` 映射为中文；无 `meta.json` 的目录不返回。桌面 `/logs/errors*` 响应形状不变（golden 不受影响）。
- **Kotlin**：
  - `OasModels.kt`：`OasErrorLogMeta`、`OasErrorLogMetaList`；`OasApi.getScriptErrorLogMeta()`。
  - `OasController`：`errorMetaCache`（随列表刷新）；`toErrorLogItem(entry, meta)` 用 meta 的 `task/taskLabel/summary/config/timeText` 覆盖，缺失时回退 `scriptName`；`refreshErrorLogs` 同时拉列表 + meta；`openErrorLog` 复用缓存或按需拉 meta；`deleteErrorLog` 沿用缓存并从缓存移除被删项。
  - `HomeScreen.kt`：错误列表时间行显示 `配置 · 时间`，摘要按已有样式显示；错误详情头部在标题（中文任务名）下显示 `配置 · 时间` 与红色摘要（最多 2 行省略）。
- **测试与验证**：
  - `tools/contract_test.py` 新增 `GET /android/logs/errors/meta (android extension)` 组：旧英文 `taskLabel` 映射中文、中文 `taskLabel` 原样保留、无 `meta.json` 目录不返回、清空错误目录后返回 `{items:{}}` → **29 组通过**；`golden_diff.py` **31 例 PASSED**。
  - `:app:compileDebugKotlin :app:compileDebugJavaWithJavac --offline`、`:app:assembleRelease --offline` 成功；真机（PHB110）临时 debuggable 覆盖安装（验证后恢复 build 配置并重打正式包）：错误列表 4 条旧记录全部显示 `个人突破`（旧 meta `RealmRaid` 经映射）+ `CDB/CDB-HJ · 时间` + 摘要（`Network error` / `IllegalStateException: 游戏进程已退出…` 两行省略）；点开详情头部显示 `个人突破` + `CDB · 12-17 10:36:30` + 红色 `Network error`，截图与日志正常，无崩溃。

### Step 15（契约文档状态回填：§0/§3/§4.6/§5/§6/§7 与代码现状对齐）— 2026-12-17

- §0：OAS 基准注明初始冻结 `845c8fe7` 与当前运行时 `5d73a2c`（branch `fix-jp`，dirty）。
- §3：状态列按当前代码回填——3.1 全部路由（1/2/3/4/5/6/7/8/9/10/11/12/13/16/17/18/19/20/23）标 ✅ 并注明实现落点（Step 1/2/3/4/5b），14/15 路由+API 就绪但 UI 未接拖拽复制入口标 🟡；3.2 日志 24/26/27/28 改 ✅（26/27 注明 🧩 meta 扩展）；3.3 统计 29/30 改 ✅；3.4 仅保留 `notify_test` ❌（本地通知已可用无测试入口）与 `export_diagnostic` 🟡。
- §4.6：安卓映射说明改为「一次性 `{result}` 事件、无 id/重放，Step 13 带中文 `taskLabel`」。
- §5：API/WS/args/dashboard/statistics/log/translation 各行改为当前落点与状态（`api/OasApi.kt`、`api/OasModels.kt`、`script/ScriptRegistry.kt`、`api/OasScriptApi.kt`、`engine/TaskDashboard.kt`），保留 dashboard 🟡（未接拖拽复制 UI / 关联配置 scope）。
- §6：替换清单逐行标注落地 Step（Step 8 已删旧写 RPC；当前仅保留 `list_presets/task_catalog/schedule_view/labels/initialize/start_scheduler/refresh_schedule` 内部 helper）。
- §7：验收清单全部勾选并注明实际实现（golden 31 例 + contract_test 29 组；未按路由目录拆夹具、未接 CI）。
- §8：补充 `income_router.py`/`log_income.py`/`zh-CN.json` 与 🧩 扩展路由来源。
- 校验：`contract_test.py` 29 组通过、`golden_diff.py` 31 例 PASSED 不变（仅文档改动）。

### Step 16（真机通知栏中文验证 + TaskEnd 英文消息/GotoMain 噪音修复）— 2026-12-18

- **真机链路**：PHB110（`192.168.66.33:5555`）未安装外部 Shizuku（`moe.shizuku.privileged.api` 不存在），应用通过「内置 ADB」免调试通道连接（`[连接] 免调试通道：命中上一会话遗留的桥接 binder，直接接管 … Shizuku 服务已连接 · 内置 ADB`，uid=2000），设备弹层显示「Shizuku 服务 · 已连接」；冷启动后需在「设备与游戏」点一次「授权并连接」（当前不自动重连，见遗留）。
- **问题 1（TaskEnd 英文消息）**：`TaskEnd('TalismanPass')` 的参数只是任务 ID，`android_host._handle_task_exception` 把 `str(e)` 当 `message` 发送，`MonitorService.handleResult` 又优先显示 `message`，导致完成通知变成「花合战：TalismanPass」。
  - `android_host.py`：`TaskEnd` 时 `message=''`；`MonitorService.java`：防御性忽略 `status=finished && (error=TaskEnd || message==task)` 的 message。
- **问题 2（GotoMain 噪音）**：调度器每次进入等待都会运行内部任务 `GotoMain`（返回庭院），其 `TaskEnd` 结果帧会在真实任务完成后约 1–2 秒内覆盖通知（实测完成「花合战」后立刻被「返回庭院：任务完成」覆盖）。
  - `android_host.py`：`TaskEnd` + `command == 'GotoMain'` 不发布结果帧（失败仍上报）；
  - `MonitorService.java`：兜底忽略 `task=GotoMain && status=finished` 的结果帧（兼容旧运行时）。
- **测试**：`tools/contract_test.py` 新增 `result channel payload (TaskEnd message cleared, GotoMain success silent)` 组（TaskEnd→finished 且 message 为空、taskLabel 中文；GameStuckError→game_stuck 且 message 保留；GotoMain 成功不发布、GotoMain 失败仍发布）→ **30 组通过**；`golden_diff.py` **31 例 PASSED**。
- **真机验证**（PHB110，正式 release 包）：
  - `contract_test` 后重打 `assembleRelease` 覆盖安装；连接内置 ADB 后临时禁用「个人突破」、将「花合战」设为立即运行、启动调度；
  - 设备端高频采样通知文案约 2 分钟：仅出现 `OASA · 任务完成 / 花合战：任务完成`（204 次采样保持稳定，无 `TalismanPass`、无 `返回庭院` 覆盖）；通知栏截图确认标题「OASA · 任务完成」、正文「花合战：…」；
  - 验证后停止调度、恢复「个人突破」启用（已启用 22）；「花合战」下次运行时间由 OAS 正常回写（05:58）。

### Step 17（运行时快照新鲜度：source 摘要 + build.ps1 自动重建 + CI 契约测试）— 2026-12-18

- **问题**：`app/src/main/assets/runtime/oas-runtime.zip` 被 `.gitignore` 忽略，`build.ps1` 不自动重建，OAS 本地改动后 APK 内运行时可能过期；CI 未跑 Python 契约测试。
- **新增**：
  - `tools/runtime_source.py`：`collect_entries(source)`（与 `export-runtime.py` 同一套文件收集规则）+ `entries_digest(entries)`（对排序后 `name\0size\0mtime_ns\n` 做 SHA-256，仅 stat 不读内容）。
  - `tools/check-runtime.py`：比对 `oas-runtime.zip` 与 `source.json` 的 `archiveSha256`、`source.json` 内 `inputDigest` 与当前源目录摘要；退出码 0=fresh、1=stale（缺 zip / 缺 digest 也算 stale）；`--source` 默认 `OASA_OAS_SOURCE` 或 `D:/PythonProgram/OnmyojiAutoScript`，支持 `--json`/`--quiet`。
  - `tools/requirements-test.txt`：契约测试所需 Python 依赖（干净 venv 可安装）。
- **改动**：
  - `tools/export-runtime.py`：复用 `runtime_source`，把 `inputDigest` 写入 zip 内 `runtime-source.json`、`manifest.json.source` 与 `source.json` 顶层。
  - `build.ps1`：新增 `-OasSource`、`-SkipRuntime`；构建前若源目录含 `script.py` 则跑 `check-runtime.py`，stale 自动执行 `export-runtime.py`；无源目录且 zip 缺失时报错。
  - `.github/workflows/release-apk.yml` / `release-runtime.yml`：导出后执行 `check-runtime.py --source upstream-oas`、安装 `requirements-test.txt`、跑 `contract_test.py`。
- **验证**：重新导出运行时（3725 文件 / 59 任务，`sourceCommit 5d73a2c`），`check-runtime` fresh；伪造源目录返回 stale；`contract_test.py` 30 组通过；两 YAML 通过 PyYAML 解析校验。提交 `b4f1621`。

### Step 18（JVM 纯逻辑单元测试：结果通知/模型解析/脚本注册/结果文案）— 2026-12-18

- **新增依赖**：`app/build.gradle.kts` 增 `testImplementation("org.json:json:20160810")`（离线缓存可用），使纯 Java/Kotlin 单测不依赖 Android framework。
- **测试文件**（`app/src/test/java/com/oas/android/`）：
  - `ResultNoticeTest.java`（13 例）：`ResultNotice.describe` 各状态标题/正文/重启提示、`GotoMain+finished` 静默、`TaskEnd` 清空 message、`statusLabel`/`errorLabel` 映射；
  - `api/OasModelsTest.kt`（7 例）：`OasErrorLogMetaList`、`OasSchedule`、`OasScriptState`、`OasErrorLogList` 解析与缺省值；
  - `script/ScriptRegistryTest.kt`（5 例）：脚本注册/查找/中文标签回落；
  - `ui/ResultTextTest.kt`（5 例）：`resultStatusText` / `resultText` 文案。
- **验证**：`:app:testDebugUnitTest --offline` 共 30 个用例通过（`ResultNoticeTest 13, OasModelsTest 7, ScriptRegistryTest 5, ResultTextTest 5`）；`:app:assembleRelease --offline` 成功；`contract_test.py` 30 组、`golden_diff.py` 31 例、`check-runtime` fresh。提交 `3af417d`。

### Step 19（大文件拆分：HomeScreen / IncomeScreen / OasController）— 2026-12-18

纯搬运重构，不改行为；跨文件引用的顶层函数由 `private` 改为 `internal`，每个新文件保留原 package 与 import 头。

- **`HomeScreen.kt`（1769 → 314 行）**，拆出：
  - `ConfigCollectionPanel.kt`（304）、`PresetDialogs.kt`（192，含 `internal fun TaskPreviewRow`）、`OverviewColumn.kt`（329）、`LogCenterPanel.kt`（645）、`ScreenDestination.kt`（240）、`ResultText.kt`（90）。
- **`IncomeScreen.kt`（1047 → 547 行）**，拆出：
  - `IncomeFormat.kt`（176：格式化/字段标签/趋势点构造）、`IncomeTrend.kt`（441：趋势区/图表/状态盒）。
- **`OasController.kt`（1662 → 737 行）**，拆出：
  - `ControllerModels.kt`（数据类 `TaskItem/PresetItem/ErrorLogItem/ErrorLogDetail/StatsTaskRun/StatsTaskSummary/StatsDayData` + `ShizukuStage`）；
  - `OasControllerLogs.kt`（218：历史日志流 + 错误日志）、`OasControllerStats.kt`（128：统计日数据 + 实时流）、`OasControllerIncome.kt`（153：资产/收益）、`OasControllerSystem.kt`（410：连接/Shizuku/悬浮球/设备/系统开关/更新/截图/错误导出）；跨文件成员改为 `internal`（属性 setter 亦为 `internal set`），`MainActivity` 显式 `import com.oas.android.ui.onResume`。
- **验证**：`:app:compileDebugKotlin --offline`、`:app:testDebugUnitTest --offline`（30 例）、`:app:assembleRelease --offline` 成功；`contract_test.py` 30 组、`golden_diff.py` 31 例通过、`check-runtime` fresh。

### Step 20（大文件拆分第二批：StatisticsScreen / TaskScreen / OasxArgsForm / FloatingOverlayController）— 2026-12-18

纯搬运重构，不改行为；跨文件引用的顶层声明由 `private` 改为 `internal`，新文件保留原 package 与 import 头。

- **`StatisticsScreen.kt`（998 → 356 行）**，拆出：
  - `StatsFormat.kt`（180：`StatsMetric`/`StatsSortField` 枚举、调色板、时间/时长/数值格式化、`hourlyBuckets`、`restrictToHour`）；
  - `StatsCharts.kt`（524：`activeSpan`/`trackCaption`、`StatsHero`、`StatsSummaryStrip`、`StatsHourTracks`/`HourTrackRow`/`HourFilterBadge`、`StatsMetricRow`/`StatsAxisHeader`/`StatsBarRow`/`StatsDetailSection`）；`StatsPillChip` 改 `internal`。
- **`TaskScreen.kt`（642 → 305 行）**，拆出：
  - `TaskStatusPanel.kt`（318：`OasxPanelToolbar`、`TaskStatusPanel`、`TaskStatusRow`、`TaskActionButtons`、`RowActionIcon`、`TaskDateTimeDialog`）；
  - `TaskFormat.kt`（76：`OverviewBucket`、`parseOasxDateTime`、`isTaskDueOrNow`、`bucketOf`、`bucketPriority`、`formatOasxClockOnly`、`formatOasxNextRun`）；
  - `StatusPanels.kt`（70：`LoadingPanel`、`EmptyPanel`、`ErrorPanel`）。
- **`OasxArgsForm.kt`（661 → 292 行）**，拆出：
  - `OasArgsDraftModel.kt`（144：`OasArgChange`、`OasArgsDraftModel`、`jsonEquivalent`、时间/日期正则）；
  - `OasxArgFields.kt`（295：`OasxArgField`、`OasxArgTextField`、`OasxArgDateTimeField`、`OasxArgumentLayout`、`OasxEnumDropdown`）。
- **`FloatingOverlayController.kt`（1618 → 732 行）**，拆出：
  - `OverlayModels.kt`（167：`OVERLAY_RESERVED_PRESETS`、`OverlayLifecycleOwner`、`OverlayTab`、`OverlayPreset`、`OverlayTask`、`OverlayUiState`）；
  - `OverlayRoot.kt`（247：`OverlayRootContent`、`OasFloatBall`）；
  - `OverlayPanels.kt`（539：`OasExpandedOverlayPanel`、`OverlayPresetTab`、`OverlayTaskScheduleTab`）；
  - `OverlayTabs.kt`（344：`OverlayScreenTab`、`OverlayLogTab`）。
- **验证**：`:app:compileDebugKotlin --offline`、`:app:testDebugUnitTest --offline`（30 例）、`:app:assembleRelease --offline` 成功；`contract_test.py` 30 组、`golden_diff.py` 31 例通过、`check-runtime` fresh。

### Step 21（WeeklyTrifles 分享到 X：分享界面覆盖虚拟屏导致任务卡住）— 2026-12-18

- **现象**：WeeklyTrifles（地鬼/秘闻/每周分享）点击「分享到 X」后，X（`com.twitter.android`，经 `XChatShareActivity` 中转）打开在游戏所在的虚拟屏上、位于游戏之上，任务后续截图全部识别到 X 界面而无法继续；OAS 侧此前一直未提交相关修复。
- **根因**：
  - 旧实现 `_reclaim_share_app()` 试图 `device.keyevent('4')` 关掉分享页，但 `DeviceBridge.keyEvent()` 先调用 `requireForeground()`（`TaskController.isTopOnDisplay(expected, displayId)`）；X 在顶层时直接抛 `IllegalStateException("应用不在目标屏幕前台")`，返回键**一次都没注入**。
  - `device.top_package()`（`DeviceBridge.topPackage()` 取 `dumpsys activity activities` 第一个含 `topResumedActivity` 的行）取到的是 **Display #0 主屏** 的包名，不是虚拟屏上的 X，旧 `_share_covering_game()` 判断也不可靠。
- **真机实测（PHB110，Android 16，虚拟屏 Display #17）**：
  - `am start --display 17 -a android.intent.action.SEND -t text/plain -n com.twitter.android/com.x.android.lib.XChatShareActivity` → Display #17 `topResumedActivity=com.twitter.android/com.x.android.main.MainActivity`（X 与游戏同屏且在游戏之上）；
  - 在虚拟屏上 `input -d 17 keyevent 4` 两次可关闭 X 回到游戏；`TaskController.moveExisting(gamePackage, displayId)`（`moveRootTaskToDisplay`/`setFocusedTask`）也能直接把游戏任务切回前台，即使 X 弹出确认/放弃编辑弹窗同样有效。
- **修复**：
  - AIDL `IDeviceBridge.aidl` 新增 `String reclaimGame(int waitMs)`；`PythonHost.java` 暴露 `reclaimGame(int)`；
  - `TaskController.java` 新增 `topPackageOnDisplay(int display)`（按 display 过滤 `getRunningTasks`，取该屏顶层任务包名）；
  - `DeviceBridge.java` 新增 `reclaimGame(int waitMs)`：等待最多 `min(15000, waitMs)` 直到游戏不再是目标屏顶层（未覆盖返回 `game`）；最多 8 轮——优先 `TaskController.moveExisting(pkg, target)` + `abandonStaleFrames()` 把游戏任务切回虚拟屏顶层；未恢复时定位「实际被覆盖的屏幕」，用 `injectKeyOnDisplay()`（`ShellContext` 反射 `InputService.injectInputEvent` + `InputEvent.setDisplayId`，不受前台门禁限制）注入 BACK；返回 `ok|still presses=N dismissed=<包名> moved=1?`；
  - `android_oas/device.py` 新增 `Device.reclaim_foreground(wait_ms=4000)`，优先调用 `host.reclaimGame`，旧 APK 无此方法时回退原 `app_is_running + keyevent('4')` 逻辑；
  - OAS `tasks/WeeklyTrifles/script_task.py`（提交 `647919b4`）：`_reclaim_share_app()` 改为调用宿主 `reclaim_foreground(SHARE_APP_WAIT_MS=4000)`，桌面模式 `is_desktop` 跳过；调用点不变（`click_share()` 与 `_share_collect()` 点击 X 分享后）。
- **真机验证**：虚拟屏上 X 覆盖游戏时，桥接 `reclaimGame` 返回 `ok presses=0 dismissed= moved=1`，`Display #17 topResumedActivity` 回到 `com.netease.onmyoji.na/com.netease.onmyoji.Client`（`moveExisting`/`setFocusedTask` 路径生效；BACK 注入路径作为兜底，系统层 `input -d N keyevent 4` 已验证可用）。注意旧 `oas_shell` 进程会沿用旧 APK 代码，需杀进程重连后才是新实现。
- **运行时**：重新导出（3725 文件 / 59 任务，`sourceCommit 647919b`，`inputDigest 39bcb886…`）；`check-runtime` fresh。
- **文档/构建**：`tools/contract_test.py` 30 组、`golden_diff.py` 31 例通过。

### Step 22（WeeklyTrifles 分享仍报错 + 关闭 OASA 后重连丢失虚拟屏/游戏）— 2026-12-18

- **问题 A：WeeklyTrifles 仍报 `游戏不在目标屏幕最前方，已停止触控`**
  - **复现日志**：`01:41:24.329 Click (813,664) @ COLLECT_WT_COLLECT_TWITTER` → 游戏在虚拟屏拉起系统分享面板 `com.android.intentresolver/.ChooserActivityLauncher`（位于游戏之上）→ 5s 内截图全是分享面板，`Not appear qr code, maybe already shared, skip` → 下一段准备触控时 `DeviceBridge.pressAndDrag` 的前台检查 `TaskController.isTopOnDisplay(gamePackage, displayId)` 为 false，直接抛 `IllegalStateException`，整个 `:script` 进程退出。
  - **根因**：`_share_collect()` 原用 `ui_click_until_appear_or_timeout(...)` 点击 `COLLECT_WT_COLLECT_TWITTER`，点击后不收回分享面板；`click_share()` 首个点击循环同样没有 `_reclaim_share_app()`。且 `pressAndDrag` 遇到非游戏顶层时直接杀任务，没有收回兜底。
  - **修复**：
    - OAS `tasks/WeeklyTrifles/script_task.py`（提交 `f234e210`）：`_share_collect()` 改为手写 5s 循环，每次点击 `I_WT_COLLECT_TWITTER` 后调用 `_reclaim_share_app()`；`click_share()` 首个点击循环补上 `_reclaim_share_app()`；`_reclaim_share_app()` 返回 `bool`，宿主返回 `still*` 时再等最多 3s 确认游戏回到前台（`SHARE_APP_WAIT_MS` 2500）。
    - Android `DeviceBridge.java`：`injectKeyOnDisplay()` 反射 `InputService.injectInputEvent` 失败时回退 `input -d <display> keyevent 4`；新增 `dismissOverlayOnDisplay()`（顶层包非游戏、非 OASA 时注入 BACK 并等待回到游戏）；`pressAndDrag()` 前台检查改为先尝试 `dismissOverlayOnDisplay()`，成功则继续触控，仍失败才抛原异常；`reclaimGame()` 增加 `OAS` 日志（BACK 注入目标屏与顶层包、最终结果）。
  - **真机验证**（PHB110，Android 16，虚拟屏 Display #20）：完整跑 WeeklyTrifles：每次点击「分享到 X」后日志出现 `reclaimGame BACK -> display=20 top=com.android.intentresolver`、`reclaimGame ok presses=1 dismissed=com.android.intentresolver moved=1`、`Share app reclaim: ok ...`；5s 后正常跳过二维码并继续 `SHARE AREA BOSS` 等后续流程，最终 `Scheduler: End task WeeklyTrifles`（`next_run 2026-12-25`），全程无 `ERROR`、无新的 `log/error` 文件。
- **问题 B：关闭 OASA 后虚拟屏/游戏被释放，重开需重新启动游戏**
  - **根因**：桥接进程 `com.oas.android:oas_shell` 独立存活（关闭 App/force-stop 后仍保留虚拟屏与游戏）。App 冷启动后 `BridgeAttachProvider.offered`（进程内静态变量）为空，桥接心跳每 5s 才发布一次；`connectAuto()` 在 `offered == null` 时直接进入 `probePort(5555) → connectEmbedded()`，其 cleanup 命令 `kill -9 $(pidof com.oas.android:oas_shell)` 会杀掉仍在运行的旧桥，旧桥持有的虚拟屏与游戏任务随之销毁。用户重开 App 后立即点「授权并连接」正好命中该时间窗。
  - **修复**（`DeviceSession.java`）：`attachEmbeddedBinder()` 成功时写入 `MainActivity` prefs `bridgeRunning=true`、`linkToDeath` 时置 false；`connectAuto()` 在「遗留 binder」分支后新增分支：若 `offered == null && wasBridgeRunning()`，先等一次心跳（最多 5.6s）并直接接管（`heartbeat-wait`），超时才判定旧桥退出并走 5555 重建。`attachEmbeddedBinder()` 同时校验桥接 `status()` 的 `version` 必须等于 `BuildConfig.VERSION_CODE`（旧版本桥接在 APK 升级后会被识别并重建，避免沿用旧代码）。
  - **真机验证**：`am force-stop com.oas.android` 后 `oas_shell` PID `12388`、虚拟屏 Display #20、游戏 PID `12568` 全部存活；重新打开 OASA 点「授权并连接」，日志 `bridge attached via heartbeat-pending, uid=2000, version=26`，`oas_shell` PID 不变、Display #20 与游戏原样保留。

### Step 23（任务页不显示「运行中」、运行中任务可被取消、排序失效）— 2026-12-18

- **现象**：调度器运行时，任务页仍按普通时间列表展示，没有「运行中」徽标、运行中任务不在队首，勾选/立即运行/等待仍可对运行中任务操作（可被取消勾选），排序与 OASX 不一致。
- **根因**：`de07ab5`（1.0.14 起）把 `OasController.applyScheduleSnapshot()` 合并逻辑替换为 `TaskDashboard.rows()`（catalog + 调度帧，帧里已正确算出 `running`），但 `parseTasks()` 仍沿用旧实现把 `TaskItem.running` **写死为 false**，导致 TaskDashboard 产出的 `running` 字段被丢弃：
  - `TaskStatusPanel` 的 `bucketOf()` 永远进不了 `RUNNING` 桶 → 无「运行中」徽标、排序退化为纯 `nextRun`；
  - `locked = task.running || ...` 恒为 false，`mutateSchedule()` 的 `if(task.running)` 拦截失效 → 运行中任务仍可被取消勾选/改时间；
  - 任务目录页与批量调度的 `!task.running` 过滤同样失效。
  - 注：Step 22（DeviceSession 心跳接管 / DeviceBridge 分享面板收回）与本次无关；悬浮窗 `parseOverlayTasks()` 自行从 `ScriptSnapshot` 取 `runningTask`，未受影响。
- **修复**：新增 `ui/ControllerModels.kt` 的 `internal fun parseDashboardTasks(raw, preset, runActive)`，读取行内 `running` 并用 `session.taskActive.get() && preset == session.runningPreset` 兜底过滤（防止被杀的调度进程留在缓存 dashboard JSON 里的 `running:true` 复活）；`OasController.parseTasks()` 改为调用该函数。
- **测试**：新增 `ui/TaskDashboardTest.kt`（3 例：运行中槽位保留/排序桶、无运行会话丢弃陈旧 running、空闲帧无运行任务）；`:app:testDebugUnitTest` 33 例通过。
- **真机验证**（PHB110，虚拟屏 Display #21，配置 CDB-HJ）：调度运行 RealmRaid 时，任务页第一行显示 `02:38 个人突破 [运行中]`（绿底选中条），后跟 `02:32 探索`、`07:27 结界蹭卡`；点运行中行勾选弹出 Toast「「个人突破」正在运行中，结束后才能调整」，任务不被取消；快捷按钮置灰。验证后已停止调度。

### Step 24（另一设备 `ValueError: 预设不存在：android`，快捷调度按钮点击无反馈）— 2026-12-18

- **现象**：另一台设备（全新安装/配置目录为空）打开主页「总览」显示 `ValueError: 预设不存在：android`、共 0 项、暂无任务；配置卡右上角的批量「立即运行 / 置为等待」按钮点击无任何效果。
- **根因**：
  - `bootstrap._list_presets()` 在 `config/*.json` 为空时会虚构一个占位预设 `android`，UI 也默认选中 `activePreset=android`；但 `bootstrap.config('android')` 要求 `config/android.json` 已存在，否则抛 `ValueError('预设不存在：android')`。全新安装从未写入该文件，于是 `schedule_view` / `task_catalog` 之后的调度面板全部失败（`_config_names()` 反而返回空，与占位预设不一致）。
  - 任务数为 0 时配置卡 `hasBulkTasks=false`，两个批量快捷按钮被禁用且静默吞掉点击；同时 `RowActionIcon` / `ChipIcon` 对锁定（运行中/未启用/提交中）行也是 `enabled=false`，点击没有 Toast 解释。
- **修复**：
  - `bootstrap.py`：新增 `_has_saved_preset()`；`config(preset)` 在文件缺失时，若 `name=='android'` 或目录里没有任何已保存预设，就调用 `_load_config(name)` 用默认值生成并保存 `config/<name>.json`（走 `_normalize_android_device` 写手机端设备字段），其余不存在的名字仍抛 `ValueError('预设不存在：…')`。
  - `OasController.mutateSchedule()`：补充 `!task.schedulable` 与快捷操作（`action != null`）要求 `task.enabled` 的拦截提示；`RowActionIcon` / `ChipIcon` 改为始终可点（保留置灰外观），点击后由 `mutateSchedule` 用 Toast 说明原因（运行中/未启用/提交中/批量调度中）。
  - `tools/contract_test.py`：新增全新配置目录场景——`schedule_view('android')` 自动落盘 `config/android.json`，任意缺失名字仍报 `预设不存在`。
- **验证**：`contract_test` 全部通过（含 fresh default preset materialized）；`golden_diff` 通过；`:app:testDebugUnitTest` 33 例通过；`:app:assembleRelease` 成功。
- **注意**：本地 OAS 源仓库 `D:/PythonProgram/OnmyojiAutoScript` 在 14:14–18:27 有新的未提交改动（`module/config/*`、`script_router.py`、`tasks/AutoStory`、`tasks/CustomTask`、DailyTrifles 等），`check-runtime` 因此报运行时快照过期；本轮 Android 修复不依赖这些 OAS 改动，未重新导出 runtime。
- **补充（快捷操作点击后的颜色反馈）**：用户指出桌面端点击「立即运行 / 置为等待」后对应图标会变色，Android 任务页（`TaskStatusRow`）此前没有传 `appliedActions`，所以点了不变色。现按 OASX `_TaskRowTile` 补齐：`RowActionIcon` 增加 `active/activeTint`，点击成功写入 `appliedActions[task.id] = "run"|"wait"` 后闪电图标染 teal、时钟图标染 blue（失败时移除标记）；目录页 `ChipIcon` 让 `active` 优先于禁用置灰；切换预设或运行结束时清空标记（对齐 OASX `didUpdateWidget` / `ScriptState != running`）。

### Step 25（发布包含未提交改动；同步 OAS 27659f7 发布 1.0.17-jp）— 2026-12-18

- **疑问**：1.0.15/1.0.16 的 runtime `source.json` 记录 `dirty: true`，发布包带了 OAS 工作区未提交的改动。
- **原因**：`tools/export-runtime.py` 打包的是 OAS 工作区实际文件（不是按 git 提交打包），`source.json` 如实记录 `sourceCommit=f234e21` 且 `dirty=true`。当时 WeeklyTrifles 已提交，但工作区里 DailyTrifles 等本地改动尚未提交，被一并打进了 1.0.15/1.0.16 的 runtime；`publish_gitee.py` 没有校验 dirty，于是直接发了出去。
- **现状**：OAS `fix-jp` 已提交这些改动（`bed81a69` 自动剧情与自定义任务编排、`c0c3e735` DailyTrifles 日服寮祈愿适配、`50f44826` Delegation 修正、`b2365108` 删除素材重裁清单、`27659f71` 探索推进任务），工作区干净。重新导出 runtime：`sourceCommit 27659f7`、`dirty=false`、`taskCount 62`、`inputDigest 4898cbb9…`、`archiveSha256 a5aaadec…`。
- **防呆**：`publish_gitee.py` 发布前检查 `app/src/main/assets/runtime/source.json`，`dirty=true` 直接拒绝（确有必要时 `--allow-dirty`）；`export-runtime.py` 在 dirty 时打印警告。
- **夹具**：OAS 新增 `gamehelper` 菜单组（AutoStory/ExplorationFight/CustomTask）与配置导出新段，用 `tools/golden_diff.py --update` 走桌面真实路由重新生成 `oas_golden.json`（+6 行），31 例全通过；`contract_test.py` 通过（含 62 任务翻译覆盖）。
- **构建发布**：`versionCode 29` / `1.0.17-jp`；`build.ps1 -Release` 成功（33 单测 + lintDebug）；`dist/OASA-1.0.17-jp.apk`（315,035,955B，sha256 `f7a516e1…`）；删除旧 `v1.0.15-jp` Release（id 1469914）后发布 `v1.0.17-jp`（runtimeVersion `2026.12.18.2224`）。
- **已知限制**：桌面新增的 `/config/{script}/{task}/list`、`/config/{script}/CustomTask/entry-args` 路由与 `task_list` 编排控件尚未移植到 Android；配置页对 CustomTask 的 `task_list` 目前按文本 JSON 编辑（`script_set_arg` 可解析保存）。
- **发布续传**：v1.0.17-jp 首次上传 part02 时 Gitee 写超时中断；`publish_gitee.py` 改为跳过 release 中已上传的同名资产、单资产最多重试 3 次（timeout 900s），重跑后仅补传 part02–04，全部匿名校验 HTTP 200；线上 `runtime-source.json` 确认为 `sourceCommit 27659f7`、`dirty=false`。

### Step 26（更新下载 HTTP 429；补齐 CustomTask 编排控件）— 2026-12-18

- **HTTP 429 原因**：Gitee 对匿名下载大附件有频率限制，同一 IP 短时间连续拉取大文件会返回 `429 Too Many Requests`。App 下载 APK 分片（4×78MB）逐片请求、未带 `User-Agent`，遇到 429/5xx 直接失败且无重试，于是提示 `下载 APK 分片失败（HTTP 429）`。
- **修复**：
  - `ApkUpdateManager`：所有请求加 `User-Agent: OASA/<version>`；分片/单文件下载遇 429/5xx/IO 异常自动重试最多 4 次（退避 1s/2s/4s，尊重 `Retry-After` 上限 30s），分片间隔 250ms；重试时回滚该分片已写字节与进度并从分片起点重下；429 提示改为「Gitee 下载限流，请稍后重试」。
  - `RuntimeUpdater`：`fetchText`（Gitee latest tag API）、`checkUpdate`、`applyRuntimeUpdate` 下载脚本包同样加 429/5xx/IO 重试与 429 提示。
- **CustomTask 编排控件**（1.0.17 遗漏）：
  - 后端 `android_oas/oas_router.py`：新增 `POST /{script}/{task}/list`（`action`: `list`/`add`/`reorder`/`remove`/`preview`，对齐桌面 `script_router.change_task_list`，另支持只读 `list` 返回 `list_payload()`）、`POST /{script}/CustomTask/entry-args`（预览未保存条目参数）；`_script_set_arg` 支持 `types=task_list` 的 JSON 解析。
  - Android `OasxArgsForm`：`task_list` 组改用专用 `OasxCustomTaskListCard`（任务清单多选 + ↑ 排序、追加同类任务下拉、编辑任务下拉、条目列表带删除按钮）；`OasApi.changeTaskList`/`customTaskEntryArgs`；`OasController` 加载/保存/删除后刷新 `customTaskEntries` 与参数分组；`OasArgsDraftModel.changes()` 把 `task_list` 组放到最后提交，避免 `task_types`/`append_entry` 重建条目后把同批 entry 参数写错条目。
- **验证**：探测脚本验证 list/add/reorder/remove/entry-args 与错误分支（400/404）；`contract_test.py` 通过；`:app:testDebugUnitTest` + `:app:assembleRelease` 成功；MuMu 模拟器（720x1280，Android 12）实测配置页：自定义任务列表卡片正常显示，任务清单多选保存后生成条目、追加同类任务生成第 2 条、编辑任务下拉可切换、删除按钮立即删除条目并刷新、选中条目的独立参数分组随条目切换。
- **构建发布**：`versionCode 30` / `1.0.18-jp`；`build.ps1 -Release` 成功；`dist/OASA-1.0.18-jp.apk`（315,064,759B，sha256 `a789c275…`）；删除旧 `v1.0.16-jp` Release（id 1469941）后发布 `v1.0.18-jp`（runtime 同 1.0.17，未变）。

### Step 27（更新通道改为双通道：GitHub 主源 + Gitee 备源）— 2026-12-20

- **背景**：Gitee 有单附件 100MB 上限（APK 必须切片）、匿名下载大附件 429 限流、Release 配额有限需删旧版，维护成本高。改为 GitHub 主源、Gitee 备源双通道。
- **GitHub 仓库**：`MaoGi1201/OnmyojiAutoScript-Android`（public，默认分支 `main`，已推送 `9bd95b6`），本地新增远端 `github`；本机 GitHub 令牌存于 Windows 凭据管理器（`git:https://github.com`，账号 MaoGi1201，`repo`/`workflow` scope），无需写入令牌文件。
- **App 端**：
  - `app/build.gradle.kts`：默认 `releaseHost=github`、`releaseRepo=MaoGi1201/OnmyojiAutoScript-Android`；新增 `fallbackHost=gitee`、`fallbackRepo=onikiri/OnmyojiAutoScript-Android`（`BuildConfig.FALLBACK_*`，可用 `-PfallbackHost/-PfallbackRepo` 或 `OASA_FALLBACK_*` 覆盖）。
  - `RuntimeUpdater`：`normalizeManifestUrl()` 把旧版内置 Gitee 默认源（`https://gitee.com/onikiri/.../releases/latest/download/update.json`）自动迁移到 GitHub 主源；`checkUpdate()` 主源失败自动改用备源（Gitee）清单；清单新增 `fallbackRuntimeArchiveUrl/fallbackRuntimeManifestUrl/fallbackApkUrl/fallbackApkParts`，脚本包/远端清单/APK（含分片）下载失败时自动切备源；429 提示改为通用的「下载被限流，请稍后重试」。
  - `ApkUpdateManager`：`isAllowedReleaseUrl()` 同时放行主源/备源两套仓库的 Release 地址；`download()` 主源失败后按清单 fallback 字段重试。
  - `OasController` 初始化 `updateManifestUrl` 走 `normalizeManifestUrl`；新增单测 `UpdateChannelTest.kt`（4 例：默认源为 GitHub、旧 Gitee 默认源迁移、自定义源保留、白名单只放行主/备源）。
- **发布脚本**：
  - 新增 `tools/publish_github.py`：GitHub Releases API 建/复用 release，清单改写为 GitHub 直链并写入 Gitee 备源字段（APK 超 100MB 时备源写 `fallbackApkParts`）；APK 整包上传（不分片）、已上传资产跳过、单资产重试 3 次、上传后匿名校验并检查 `releases/latest`；令牌依次取 `--token` / `GITHUB_TOKEN` / `--token-file` / `git credential fill`。
  - 新增 `tools/publish_both.py`：先发 Gitee（备源，分片）再发 GitHub（主源，整包），保证 GitHub 清单里的 Gitee 备源地址已存在，且本地 `dist/update/update.json` 最终为 GitHub 主源版本。
  - `tools/publish_gitee.py`：改写 Gitee 清单时清掉 `fallback*` 字段，避免残留旧 tag 地址。
- **构建发布**：`versionCode 31` / `1.0.19-jp`；`build.ps1 -Release` 成功（单测 37 例 + lintDebug；同时修复 `build.ps1` 在 `gradlew.bat` 输出 javac 弃用警告（stderr）时被 `$ErrorActionPreference='Stop'` 中断、未复制 dist 的问题）；`dist/OASA-1.0.19-jp.apk`（315,070,271B，sha256 `6cc0b0fb…`）；runtime 同 1.0.17（`2026.12.20.1445`，sha256 `a5aaadec…`，OAS `27659f7` dirty=false）。删除旧 Gitee `v1.0.17-jp`（id 1475428）后双通道发布 `v1.0.19-jp`：Gitee 4 分片 + GitHub 整包，线上 `update.json` 与资产均校验 HTTP 200；GitHub `releases/latest` 与 Gitee latest 均为 `v1.0.19-jp`。`tools/hot-update.ps1` 改为调用 `publish_both.py`，默认发双通道。
- **迁移说明**：1.0.18 及以前版本内置的是 Gitee 源，不会自动跨到 GitHub；安装 1.0.19-jp 后旧 prefs 里的 Gitee 默认地址会自动迁移为 GitHub 主源。GitHub 资产下载会 302 到 `objects.githubusercontent.com`，国内网络不稳时可依赖清单里的 Gitee 备源字段或设置 ghproxy 镜像前缀。

### Step 28（页面加载/过场偶发「虚拟屏没有有效新画面」）— 2026-12-22

- **现象**：1.0.19-jp 运行 `DailyTrifles` 时，在庭院事务点「完了」并返回主界面后，报 `IllegalStateException: 虚拟屏没有有效新画面`，任务中止；现场截图停在带加载转圈的庭院事务页（内容基本静止的加载/过场画面），点击后约 11.6 秒才抛错（约两次 5 秒取帧超时）。
- **根因**：取帧链路把「虚拟屏没有新合成帧」当成「没有有效画面」：
  - `DeviceBridge.awaitCapture()` 只等 `captureSequence` 变化，5 秒等不到就抛错；
  - `hardware_capture.cpp` 的 `readHardwareFrame` 丢弃 `elapsedMillis() - frame.time > 5000` 的帧，且 `HardwareFramePipeline` 重试 4.9 秒后放弃；
  - 回退渲染路径 `DisplayRenderer.renderCapture()` 在 `now - lastComposition > 5000` 时直接 return。
  - SurfaceFlinger 对虚拟屏只在内容变化时送新 buffer；加载/过场画面静止超过 5 秒就没有新帧，但最后一帧仍然是当前屏幕内容，被判过期后任何截图都超时，偶发表现为「丢失虚拟屏」。
- **修复**：
  - `app/src/main/native/hardware_capture.cpp`：`readHardwareFrame` 去掉 5 秒过期判定，只要求 `frame.image` 存在，静止画面持续复用最后一帧（时间戳按本次读取刷新）；任务搬回/重建时仍由 `invalidateHardwareFrame` 清空并等待真正的新帧。
  - `DisplayRenderer.java`：去掉 `now - lastComposition > 5000` 拦截，静止时允许按需回读最后合成的纹理；`lastComposition == 0`（从未合成）仍会等待。
  - `build.ps1`：`check-runtime.py` 的 stderr 提示同样降级为 Continue（避免 stale 时构建脚本被 PowerShell `Stop` 中断）。
- **同步 OAS**：OAS `fix-jp` 新提交 `9c83952`（AutoStory 跳过按钮改日文 OCR 识别、图像服务版本不一致提示重启、ROI 外扩仅桌面独显进程）重新导出 runtime（`sourceCommit 9c83952`、dirty=false、sha256 `12467a43…`、taskCount 62）；`golden_diff.py --update` 更新夹具（config export 新增 DMM 等桌面字段 + 错误日志时区随本机时区），31 例通过；`contract_test.py` 通过。
- **构建发布**：`versionCode 32` / `1.0.20-jp`；`build.ps1 -Release` 成功（原生 `liboas_frames.so` 由 `build-frames` 重建，单测 37 例 + lintDebug 通过）；`dist/OASA-1.0.20-jp.apk`（315,057,875B，sha256 `6125bb77…`）；删除旧 Gitee `v1.0.18-jp`（id 1475653）后双通道发布 `v1.0.20-jp`：GitHub 整包 + Gitee 4 分片，线上 `update.json` 与资产校验 HTTP 200，GitHub `releases/latest` 与 Gitee latest 均为 `v1.0.20-jp`。
