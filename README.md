# wakeup-noads

WakeUp 课程表的非官方精简版：去除广告，只保留课表相关功能。

## 简介

本项目基于官方 WakeUp 课程表 APK 打补丁，去掉广告、账号、云同步等与课表无关的功能，保留本地课表管理、高校教务导入、提醒和桌面小组件。

基于 6.8.0 的构建保留高校教务、本地 CSV 和官方统一文件导入。统一文件导入使用用户选取的文件访问官方解析服务。官方 6.8.0 移除了 HTML 和旧备份文件的直接导入入口。

每个版本的具体改动见 [Releases](https://github.com/Lorikein12138/wakeup-noads/releases) 中的「更新内容」。

本项目由社区独立维护，与 WakeUp 原应用开发者及运营方没有隶属或合作关系。

## 下载与安装

1. 在 [Releases](https://github.com/Lorikein12138/wakeup-noads/releases) 下载最新正式版 APK。
2. 核对 APK 的 SHA-256 与 Release 中「版本信息」一致。
3. 安装前请先备份课表等重要数据。

- 系统要求：Android 7.0 及以上。
- 包名为 `io.github.wakeupnoads`，可与官方 App 同时安装，两者数据互不共享。

## 问题反馈

请通过 [Issues](https://github.com/Lorikein12138/wakeup-noads/issues) 反馈，并写明：

- 机型、Android 版本、应用版本；
- 操作步骤、实际表现和期望表现；
- 应用崩溃或异常退出时，请附上「我的 → 本地日志」中导出的日志。

请勿在 Issue、截图或日志中提交密码、Cookie、Token、验证码或个人教务信息。

## 源码构建

### 仓库结构

| 目录 | 内容 |
|---|---|
| `patches/` | 补丁规格、包名配置及工具链锁定文件 |
| `runtime/` | 注入应用的 Java 运行时代码（如本地日志） |
| `scripts/` | 构建、测试和签名脚本 |
| `tests/` | 补丁与运行时测试 |

### 环境

- Windows、PowerShell 7
- JDK 与 Node.js（已用 JDK 25、Node.js 24 验证）

### 准备输入文件

以下文件不在仓库中，需要自行准备，放到对应路径。构建脚本会按 `patches/slim-v1/toolchain-lock.json` 校验每个文件的 SHA-256，不一致时停止。

| 文件 | 路径 |
|---|---|
| 官方 WakeUp 课程表 6.8.0 APK | `baseline/wakeup-v6.8.0.apk` |
| Apktool 3.0.3 | `tools/apktool-3.0.3/apktool_3.0.3.jar` |
| Apktool 框架文件 | `tools/_cache/apktool/1.apk` |

框架文件由 Apktool 首次解包时自动生成：

```powershell
java -jar tools/apktool-3.0.3/apktool_3.0.3.jar d -s -p tools/_cache/apktool -o <临时目录> baseline/wakeup-v6.8.0.apk
```

Android Build Tools 35.0.0 会在首次构建时由脚本从 Google 官方地址下载到 `tools/` 下，并按锁定的 SHA-256 校验。

### 构建

```powershell
pwsh scripts/build.ps1 -Mode Unsigned -NodePath <node.exe 路径> -JavaHome <JDK 目录>
```

产物为未签名 APK，位于 `tools/_cache/slim-v1-build/unsigned/versionCode-<N>/`，需要用自己的密钥签名后才能安装。用不同密钥签名的 APK 无法覆盖安装本项目发布的正式版。

### 本机保存正式签名口令

维护者可在已合并的可信 `main` 工作树中，从本机交互式 PowerShell 7 录入现有主备签名身份的口令。录入后可以用同一 Windows 用户验证保存的口令，这两步只检查主备身份，不构建 APK 或消耗 versionCode。

```powershell
pwsh -NoProfile -File scripts/signing.ps1 -Action SaveLocalPassword -JavaHome <JDK 目录>
pwsh -NoProfile -NonInteractive -File scripts/signing.ps1 -Action VerifyIdentity -UseSavedPassword -JavaHome <JDK 目录>
```

密文保存在 `%LOCALAPPDATA%\wakeup-noads\release-password.dpapi`，由当前 Windows 用户的 DPAPI 保护。重新录入时给 `SaveLocalPassword` 加 `-ReplaceSavedPassword`。得到正式签名授权后，可用以下命令沿用完整发布门禁和既有的 versionCode 推导。

```powershell
pwsh -NoProfile -NonInteractive -File scripts/signing.ps1 -Action Release -UseSavedPassword -NodePath <node.exe 路径> -JavaHome <JDK 目录>
```

保存口令的入口要求进程环境中没有 `SLIM_V1_KEYSTORE_PASSWORD`。DPAPI 密文仅供本机使用，正式身份和备份仍按原流程维护。

### 测试

```powershell
pwsh scripts/test.ps1 -Suite <套件名> -NodePath <node.exe 路径> -JavaHome <JDK 目录>
```

指向 `main` 的 PR 在创建、更新提交和重新打开时会运行以下检查。

- `Repository Policy / PR Conventions` 检查分支名、PR 标题和新增提交。分支名用 `类型/小写描述`，PR 标题和新增提交的标题用 `type(scope): 中文描述`。新增提交只写标题，PR 正文照常。
- `CI / Whitespace Checks` 对 PR 基准提交与合并候选之间的差异运行 `git diff --check`。
- `CI / Node Tests` 在托管 Windows 运行可独立执行的 Node 测试。
- `CI / Java Runtime Tests` 在托管 Windows 运行 Java 运行时测试。

仅编辑 PR 标题或正文时，`Repository Policy / PR Conventions` 会按编辑事件中的标题重新运行。同一提交的三项 `CI` 检查沿用已有结果。

PR 以 squash 方式合并。合并提交只写一行标题，在当前合规的 PR 标题末尾追加 `(#实际编号)`。有多个 PR 等待合入 `main` 时，按实际 PR 编号从小到大逐个合并。

`main` 更新后，三项 `CI` 检查在该次推送的实际提交 SHA 上重新运行。空白检查比较推送前后的 `main` 提交。依赖基线 APK 的构建和教务保护在本机验证。

可用的套件名见 `scripts/test.ps1` 的 `-Suite` 参数。

## 免责声明

本项目不是 WakeUp 课程表的官方发行物，不代表原应用开发者、运营方、高校或其他第三方的立场。原应用的名称、商标、代码、界面、素材及第三方组件的相关权利归各自权利人所有，本仓库不授予任何额外的使用或再分发权利。

本项目按现状提供，不对可用性、兼容性、数据完整性、隐私或安全性作任何保证。请自行判断是否适合使用，并在安装或升级前备份数据。

高校课表导入需要访问所选学校的教务系统，账号、验证码和课表数据的处理取决于高校系统，本项目无法控制。请谨慎输入账号凭据，并遵守相关服务条款和规定。
