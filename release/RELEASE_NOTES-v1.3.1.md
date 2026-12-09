## Media Downloader v1.3.1

### 正式应用包名
- Release application ID：`com.ed.alldownload`；Debug 预览包 ID：`com.ed.alldownload.preview`。
- 正式包名从历史 `com.ep.donwnloader` 更改。Android 会将新包视为另一应用，不会自动迁移旧版数据库、设置或应用专属下载目录；安装前请保留旧版并备份需要的媒体。
- 本版本使用维护者提供的 release keystore 签名；签名证书不同于 v1.3.0。旧版包名与证书均不同，Android 不会原位升级或迁移旧版应用数据。同包名且使用相同签名的后续版本可覆盖升级。

### 界面与功能
- 原生 Compose UI 对齐 COUI-Kit 浅色蓝色设计，统一首页、任务、多选、素材库、作者、代理与设置状态。
- 修正收件箱全量批量下载/分页、多选筛选继承、作者排序/最近保存、任务计数和筛选提示。
- 代理页状态和指标绑定实际当前路线；提供复测间隔编辑、独立测速和清除已导入配置。
- 校验 Bluesky 主页抓取上限输入；任务操作使用真实支持的取消/重试（不显示未实现的暂停）。

### 安装要求
- Android 13（API 33）及以上。
