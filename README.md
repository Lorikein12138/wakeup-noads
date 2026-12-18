<div align="center">

<img src=".github/assets/wakeup-logo.webp" alt="WakeUp 课程表 Logo" width="128" />

# wakeup-noads

[![最新版本](https://img.shields.io/github/v/release/Lorikein12138/wakeup-noads?display_name=tag&sort=date&color=2563eb)](https://github.com/Lorikein12138/wakeup-noads/releases/latest)
[![Android 7.0 及以上](https://img.shields.io/badge/Android-7.0%2B-3DDC84.svg)](#install)
[![累计下载量](https://img.shields.io/github/downloads/Lorikein12138/wakeup-noads/total?color=7c3aed)](https://github.com/Lorikein12138/wakeup-noads/releases)

**WakeUp 课程表非官方精简版 · 去除广告，保留课表、提醒和桌面小组件**

</div>

## 项目概述

wakeup-noads 由社区独立维护，基于官方 WakeUp 课程表 APK 制作。精简版移除了广告、WakeUp 账号和云同步，你可以直接在手机上管理课表，也可以从学校教务系统导入课程。

## 核心功能

- **本地课表** · 在手机上添加、编辑和查看课程，无需登录 WakeUp 账号。
- **课程提醒** · 设置上课提醒，在桌面小组件中查看课程安排。
- **教务导入** · 选择学校后登录教务系统。如果学校提供多个入口，可以先选择对应的登录入口。
- **文件导入** · 在本地导入 CSV，或使用官方统一文件导入功能解析所选文件。

> [!IMPORTANT]
> **导入前请注意网络和数据去向。** 教务导入需要访问所选学校的教务系统。使用统一文件导入时，应用会将你选中的文件发送给 WakeUp 官方解析服务。若希望在本地处理文件，请使用 CSV 导入。
>
> 自官方 6.8.0 起，应用已移除 HTML 和旧备份文件的直接导入入口。

<a name="install"></a>

## 下载与安装

支持 **Android 7.0（API 24）及以上**。精简版使用独立包名 `io.github.wakeupnoads`，可与官方版同时安装。两个应用的数据互不共享。

1. 打开 [最新正式版](https://github.com/Lorikein12138/wakeup-noads/releases/latest)，从 **Assets** 中下载以 `.apk` 结尾的安装包。
2. 计算安装包的 SHA-256，与该版本「版本信息」中的 **APK SHA-256** 核对。若不一致，请勿安装。
3. 备份现有课表，在手机上打开 APK，按系统提示安装或升级。从官方版切换时，请先保留原应用，确认课表导入成功后再处理旧数据。

<details>
<summary>在 Windows 上查看 APK 的 SHA-256</summary>

在下载目录打开 PowerShell，按实际文件名替换示例中的 APK 名称。

```powershell
Get-FileHash -LiteralPath '.\wakeup-noads-v6.9.0-r1.apk' -Algorithm SHA256
```

将输出中的 `Hash` 与发布页的 APK 校验值比较。签名证书的 SHA-256 是另一项值。

</details>

<a name="feedback"></a>

## 问题反馈

请先搜索 [已有 Issues](https://github.com/Lorikein12138/wakeup-noads/issues)。如果没有相同问题，请在 [新 Issue](https://github.com/Lorikein12138/wakeup-noads/issues/new) 中提供以下信息。

- **运行环境** · 手机型号、Android 版本和精简版构建版本。
- **复现步骤** · 依次说明做了哪些操作、预期结果和实际表现。导入异常时请注明使用的导入方式。
- **异常日志** · 如果应用崩溃或意外退出，请从「我的 → 本地日志」导出相关日志。

**公开提交前，请从正文、截图和日志中移除密码、Cookie、Token、验证码和个人教务信息。**

---

<a name="build"></a>

## 源码构建

本仓库提供补丁、运行时代码和构建工具。自行构建需要另行准备官方 APK。只想安装使用，可以直接[下载已签名的 APK](https://github.com/Lorikein12138/wakeup-noads/releases/latest)。

```text
wakeup-noads/
├── patches/    补丁规则、包名配置和工具链锁定文件
├── runtime/    注入应用的 Java 运行时代码，包括本地日志
├── scripts/    构建、测试和签名脚本
└── tests/      补丁与运行时测试
```

<details>
<summary><strong>准备环境并构建未签名 APK</strong></summary>

在 Windows 上使用 PowerShell 7。项目已用 JDK 25 和 Node.js 24 验证。以下命令均从仓库根目录执行。

| 输入文件 | 项目内路径 | 准备方式 |
|---|---|---|
| 官方 WakeUp 课程表 6.9.0 APK | `baseline/wakeup-v6.9.0.apk` | 自行准备 |
| Apktool 3.0.3 | `tools/apktool-3.0.3/apktool_3.0.3.jar` | 自行准备 |
| Apktool 框架文件 | `tools/_cache/apktool/1.apk` | 首次解包生成 |

将下面的工具路径改为本机实际路径。首次构建前，使用 Apktool 完整解包官方 APK 至尚不存在的 `tools/_cache/slim-v1-decoded`，同时生成框架文件。保留未修改的基线解包目录供教务保护检查使用。

```powershell
$JavaHome = 'D:\Java\jdk-25'
$NodePath = 'D:\NodeJS\node.exe'
& "$JavaHome\bin\java.exe" -jar tools/apktool-3.0.3/apktool_3.0.3.jar d -p tools/_cache/apktool -o tools/_cache/slim-v1-decoded baseline/wakeup-v6.9.0.apk
```

首次构建时，脚本会从 Google 下载 Android Build Tools 35.0.0 到 `tools/`。构建脚本按 `patches/slim-v1/toolchain-lock.json` 校验输入文件与下载包的 SHA-256，校验失败时停止。

```powershell
pwsh scripts/build.ps1 -Mode Unsigned -NodePath $NodePath -JavaHome $JavaHome
```

未签名 APK 位于 `tools/_cache/slim-v1-build/unsigned/versionCode-<N>/`。安装前需要用自己的密钥签名。签名密钥不同的 APK 无法覆盖安装本项目发布的正式版。

</details>

<details>
<summary><strong>运行本地测试和教务保护检查</strong></summary>

沿用上面的 `$NodePath` 和 `$JavaHome`。例如，运行补丁引擎测试时使用以下命令。其他套件名见 `scripts/test.ps1` 的 `-Suite` 参数。

```powershell
pwsh scripts/test.ps1 -Suite patch-engine -NodePath $NodePath -JavaHome $JavaHome
```

验证教务导入时，先执行签前构建，再将输出中 `Pre-sign metadata` 对应的文件路径传给测试脚本。

```powershell
pwsh scripts/build.ps1 -Mode PreSignCheck -NodePath $NodePath -JavaHome $JavaHome
$MetadataPath = Read-Host '请输入本次构建生成的 pre-sign-metadata.json 路径'
pwsh scripts/test.ps1 -Suite teaching-preservation -CandidateMetadataPath $MetadataPath -CandidatePurpose pre-sign -NodePath $NodePath -JavaHome $JavaHome
```

</details>

<details>
<summary><strong>提交 PR 与持续集成</strong></summary>

面向 `main` 的 PR 在创建、更新提交或重新打开时运行以下检查。

| 检查 | 内容 |
|---|---|
| `Repository Policy / PR Conventions` | 校验分支名、PR 标题和新增提交 |
| `CI / Whitespace Checks` | 对 PR 基准提交与合并候选之间的差异运行 `git diff --check` |
| `CI / Node Tests` | 在托管的 Windows 环境运行可独立执行的 Node.js 测试 |
| `CI / Java Runtime Tests` | 在托管的 Windows 环境运行 Java 运行时测试 |

分支名采用 `类型/小写描述`，PR 标题和提交标题采用 `type(scope): 中文描述`。提交只写标题，PR 可填写正文。仅编辑 PR 标题或正文时，只有 `PR Conventions` 会按本次编辑的标题重新运行，三项 CI 检查沿用同一提交的结果。依赖官方 APK 的构建和教务保护检查在本机运行。

多个 PR 等待合入 `main` 时，按 PR 编号从小到大依次 squash 合并。合并提交只写一行，在通过检查的 PR 标题末尾追加 `(#实际编号)`。

</details>

<details>
<summary><strong>维护者专用 · 正式签名</strong></summary>

正式签名使用已合并的可信 `main` 工作树和现有主备签名身份。沿用前文的工具路径，确保当前进程未设置 `SLIM_V1_KEYSTORE_PASSWORD`。

首次在本机交互式 PowerShell 7 中录入口令，再以同一 Windows 用户验证主备签名身份。这两步不会构建 APK 或消耗 versionCode。

```powershell
pwsh -NoProfile -File scripts/signing.ps1 -Action SaveLocalPassword -JavaHome $JavaHome
pwsh -NoProfile -NonInteractive -File scripts/signing.ps1 -Action VerifyIdentity -UseSavedPassword -JavaHome $JavaHome
```

口令密文保存在 `%LOCALAPPDATA%\wakeup-noads\release-password.dpapi`，由当前 Windows 用户的 DPAPI 保护，仅供本机使用。重新录入时给 `SaveLocalPassword` 添加 `-ReplaceSavedPassword`。请单独保管签名密钥和备份。

取得正式签名授权后，使用以下命令执行完整发布检查。脚本自动推导 versionCode，并将签名 APK 输出到 `tools/release/`。

```powershell
pwsh -NoProfile -NonInteractive -File scripts/signing.ps1 -Action Release -UseSavedPassword -NodePath $NodePath -JavaHome $JavaHome
```

</details>

---

## 免责声明

本项目与 WakeUp 课程表原开发者及运营方没有隶属或合作关系，也不代表任何高校或第三方的立场。原应用的名称、商标、代码、界面、素材和第三方组件的相关权利归各自权利人所有。本仓库不授予额外的使用或再分发权利。

本项目按现状提供，不对可用性、兼容性、数据完整性、隐私或安全性作任何保证。请自行评估使用风险，并在安装或升级前备份重要数据。

教务账号、验证码和课表数据的处理取决于所选学校的教务系统，本项目无法控制。请谨慎输入账号凭据，遵守学校及相关服务的使用规定。

<div align="center">

**如果这个项目帮到了你，欢迎点个 Star！**

</div>
