# 蓝牙数据同步 · Bluetooth Data Sync

在「设置 → 工作模式」选择「扫描并上传」或「下载并广播」。一台 Android 手机可将指定设备的低功耗蓝牙（BLE）广播上传到 Cloudflare，另一台手机可[下载该设备的最新记录并广播](#下载并广播)。也可以在浏览器里查阅最近 72 小时的记录、按设备筛选并导出 CSV。

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/kidkunlazy/BLE-Receiver)

[安卓应用发布页](https://github.com/kidkunlazy/BluetoothDataSync-Public/releases) · [接收端源码](https://github.com/kidkunlazy/BLE-Receiver) · [手机配置](#手机配置) · [常见问题](#常见问题) · [构建与验证](#构建与验证)

需要支持 BLE 扫描的 **Android 5.0 或更高版本**手机。应用没有内置共享服务器。上方按钮部署云端接收服务，手机端 APK 请从发布页获取或自行构建。

## 一键部署到 Cloudflare

首次使用可按以下步骤创建自己的服务。已有接收端可直接跳到[手机配置](#手机配置)。只想临时测试可使用[本地接收端](#本地接收端)。

1. **准备两把密钥。** 用密码管理器分别生成两串不同的 64 位随机英文字母和数字，保存好。两把密钥各有用途，不能互换。
2. **[点击 Deploy to Cloudflare](https://deploy.workers.cloudflare.com/?url=https://github.com/kidkunlazy/BLE-Receiver)**，登录自己的 Cloudflare 账号，按提示连接 GitHub 或 GitLab。选择新建 Worker 和 D1 数据库，保留数据库绑定名 `DB`。
3. **填入密钥并部署。** 按下表填写，确认部署命令为 `npm run deploy`，点击 **Deploy**。模板会初始化数据表并发布 Worker。若向导没有显示密钥输入框，部署后进入该 Worker 的 **Settings → Variables and Secrets**，分别添加两个 **Secret** 并重新部署。
4. **复制地址。** 在 Worker 页面找到自己的 HTTPS 根地址。先在手机浏览器打开它，确认能看到「查看广播数据」，再用 `VIEW_KEY` 登录。刚部署时没有记录是正常的。

| Cloudflare 配置项 | 填写内容 | 在哪里使用 |
| --- | --- | --- |
| `INGEST_KEY` | 第一串随机密钥 | 手机的「接收密钥 / App Key」 |
| `VIEW_KEY` | 第二串随机密钥 | 网页看板、手机「下载并广播」的查看密钥 |

<details>
<summary>在 Windows 上生成密钥</summary>

在 PowerShell 中将下面的代码执行两次，每次保存一串新密钥。不要把密钥放进代码、网址、截图或 Git 仓库。

```powershell
$bytes = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
[BitConverter]::ToString($bytes).Replace('-', '')
```

</details>

部署后无需电脑常开。查看 [Cloudflare 部署说明](https://developers.cloudflare.com/workers/platform/deploy-buttons/)和 [D1 用量与费用](https://developers.cloudflare.com/d1/platform/pricing/)。

## 手机配置

在「设置 → 应用语言」中选择「跟随系统」「简体中文」「繁體中文」或「English」，点击「保存设置」即可切换。

假设部署得到的根地址为 `https://ble-receiver.example.workers.dev`，请把下表中的示例域名换成你自己的域名。

| 位置 | 填写示例 |
| --- | --- |
| 手机 → API URL（HTTPS） | `https://ble-receiver.example.workers.dev/ingest` |
| 手机 → 接收密钥 / App Key | `INGEST_KEY` 对应的实际密钥值 |
| 手机 → App ID（可选） | 留空。从其他接口迁移时先清除旧 ID 和密钥 |
| 浏览器 → 数据看板 | `https://ble-receiver.example.workers.dev/` |

**只有手机上传地址需要加 `/ingest`。** 浏览器打开根地址即可。

### 发送第一条记录

1. 打开蓝牙并授予[扫描权限](#权限和后台)。点「扫描附近的 BLE 设备」，选择已获授权的目标设备。也可手动填写 MAC 地址，如 `AA:BB:CC:DD:EE:FF`。
2. 点「手动发送广播数据」，检查预览，或输入 `02 01 06` 作为测试数据，然后点「发送一次」。这会写入一条记录，不会启动后台服务或通过蓝牙发射广播。
3. 手机显示 **成功 (HTTP 201)** 后，在浏览器看板点「刷新」。如果使用了示例数据，应能看到对应 MAC 地址和 `020106`。

### 自动转发

- 点「启动自动转发」立即扫描。每次只跟踪一个 MAC 地址，每轮最多扫描 60 秒，收到第一条有效广播就上传。网络失败时，下一轮重新采集，不补发历史广播。
- 在「设置」修改转发间隔并保存。默认每轮**结束后**等待 180 秒，可填 10–86400 的整数。修改后会扣除当前已等待的时间。扫描、上传和休眠都会影响实际间隔。
- 在应用或通知中点「停止转发」。更换目标设备或接收接口前请先停止。

附近设备列表扫描 15 秒，按 MAC 去重，显示设备名称、信号强度、地址和广播摘要。点设备名称即可选择设备。手动输入地址也支持连字符格式或连续 12 位十六进制。

点「查看详情」可查看设备类型和广播类型，并按收到的顺序查看标志位（Flags）、完整或缩短的本地名称、厂商数据、服务 UUID、服务数据和发射功率。广播和扫描响应中的重复字段会分别列出。厂商数据包含厂商 ID 和十六进制内容，部分常见厂商还会显示公司名称。底部可长按复制本次收到的原始十六进制数据。

### 下载并广播

1. 在支持 BLE 广播的手机上停止当前任务，进入「设置 → 工作模式 → 下载并广播」，设置下载间隔并保存。首次安装或升级默认使用「扫描并上传」。两种模式独立保存间隔、地址、设备和密钥。升级后原有间隔继续用于上传。
2. 在主界面填写 Worker 根地址（如 `https://ble-receiver.example.workers.dev`）和查看密钥 `VIEW_KEY`。也可以粘贴原来的 `/ingest` 地址，应用会自动使用 `GET /api/records` 和 `Authorization: Bearer …`。已有配套网页看板的 Worker 无需重新部署。
3. 点「从云端选择设备」选择源 MAC，或手动输入。打开蓝牙，点「启动下载并广播」。Android 12 及以上请允许「附近设备」。下载模式不扫描附近设备，无需定位。
4. 手机立即拉取该 MAC 在最近 72 小时内的最新一条记录并持续广播。每轮结束后默认等待 10 秒再检查云端，可设为 10–86400 秒。网络耗时和系统休眠可能延迟下一轮。内容相同则保持广播，内容改变则更新。下载失败、查无记录或数据无法广播时停止发射，下一轮重试。可在主界面或通知中停止任务。

**广播范围**　应用按 [Android 广播接口](https://developer.android.com/reference/android/bluetooth/le/AdvertiseData.Builder) 重建厂商数据、服务数据和服务 UUID，发送不可连接的广播。源 MAC 只用于筛选，发射地址由本机系统控制。原设备名、Flags、发射功率、字段顺序及其他字段无法照搬。主界面显示云端原始数据。传统广播支持 31 字节，更长的数据需要 Android 8 及以上且硬件支持扩展广播，接收方也要支持。超过本机容量的包不会截断发送。

**双机验证**　在上传端为测试 MAC 手动发送 `02 01 06 05 FF FF FF AB CD`。在另一台手机选择该 MAC 并启动广播。上传端点「扫描附近的 BLE 设备」，在详情中查找厂商 ID `0xFFFF` 和数据 `AB CD`。将末尾改为 `12 34` 重新上传，等下一轮下载后重新扫描，最后停止广播并确认信号消失。单独的 `02 01 06` 只有 Flags，适合测试上传，没有可重建的数据。

## 网页看板与数据保留

看板显示最近 72 小时的广播总数、设备数、最近接收时间和过去 24 小时的每小时接收量。可按 MAC 地址筛选、翻页、展开长数据并导出所选范围的 CSV。看板使用浏览器本地时间，数据库和 CSV 使用 UTC。

> [!IMPORTANT]
> 云端按每条记录的接收时间保留 **72 小时**。查询会排除已满 72 小时的记录，定时任务每 5 分钟清理一次，即使手机停止上传也会运行。首次清理也会删除已有的过期记录。升级前请先备份需要保留的数据，已下载的 CSV 需自行管理。

在 Worker 的 **Bindings** 中确认 `DB` 指向正确的 D1 数据库，在 **Settings → Triggers → Cron Triggers** 中确认有 `*/5 * * * *`。[定时触发器变更](https://developers.cloudflare.com/workers/configuration/cron-triggers/)可能需要最多 15 分钟生效。

只采集已获授权的设备。MAC 地址和广播内容可能包含敏感信息。使用 Cloudflare 时，公网请求会经过 Cloudflare。请只向可信的 HTTPS 地址发送数据。

## 常见问题

| 现象 | 排查方法 |
| --- | --- |
| 一键部署提示 `Failed to get repository contents` | 检查能否打开[公开接收端仓库](https://github.com/kidkunlazy/BLE-Receiver)。确认仓库地址无误后重试，仍然失败可用[手动部署](#手动部署到-cloudflare)。 |
| 看板显示 `Hello World!` 或手机收到 HTTP 200 | 核对域名和当前发布的 Worker 代码。App 会将 2xx 显示为成功，配套接收端写入成功时返回 **201**。 |
| HTTP 401 | 上传检查 `INGEST_KEY`，下载和看板检查 `VIEW_KEY`。请填实际密钥值。 |
| HTTP 404 或 405 | 核对路径。上传使用 `POST /ingest`，浏览器直接访问该路径会返回 405。看板在根路径 `/`。 |
| HTTP 400、413 或 415 | 分别检查 MAC 与十六进制格式、请求体大小和 JSON 内容类型。 |
| HTTP 503 | 检查密钥是否已部署、两把密钥是否不同、D1 绑定是否为 `DB`、表 `advertisements` 是否已创建。 |
| 扫描不到设备 | 确认设备正在发送 BLE 广播并检查手机权限。仅经典蓝牙配对的设备可能没有 BLE 广播。设备随机地址变更后需重新选择。 |
| 网络请求失败 | 在手机浏览器打开自己的 Worker 根地址确认网络可达。API URL 必须是完整的 HTTPS 地址，应用不跟随重定向。 |

## 权限和后台

| Android 版本 | 使用要求 |
| --- | --- |
| 5 | 使用安装时授予的蓝牙权限 |
| 6–11 | 扫描时授予位置权限并打开系统定位。Android 10–11 扫描使用定位类型前台服务，广播使用已连接设备类型 |
| 12 及以上 | 授予「附近设备」权限。应用声明 `neverForLocation`，系统可能过滤部分 BLE 信标 |
| 13 及以上 | 可额外允许通知，方便查看状态和停止转发。拒绝后仍可在应用内停止 |

自动转发由用户从界面启动前台服务。扫描和发送期间使用有限时长的唤醒锁，休眠时通过非精确闹钟辅助下一轮扫描。锁屏后频繁中断，可点「后台运行设置」检查电池策略。放宽限制会增加耗电。

系统回收服务后若重新拉起，会读取已保存的配置。应用不申请后台定位权限，没有开机自启。强行停止或重启手机后需手动启动转发。

## 其他部署方式

### 手动部署到 Cloudflare

使用本仓库的 [receiver](receiver/) 目录即可部署，无需通过 GitHub 克隆向导。以下命令适用于已安装 [Node.js 24](https://nodejs.org/) 的 Windows PowerShell。

<details>
<summary>新建 Worker 和 D1 数据库</summary>

在项目根目录执行以下命令。

```powershell
Set-Location receiver
npx wrangler@4 login
npx wrangler@4 d1 create ble-receiver
Copy-Item wrangler.example.toml wrangler.toml
```

将 `wrangler.toml` 中的 `REPLACE_WITH_YOUR_D1_ID` 换成上一步输出的数据库 UUID。保留绑定名 `DB` 和 `[triggers]` 段。依次执行以下命令，按提示分别输入两把不同的密钥。

```powershell
npx wrangler@4 d1 execute ble-receiver --remote --file=schema.sql
npx wrangler@4 deploy
npx wrangler@4 secret put INGEST_KEY
npx wrangler@4 secret put VIEW_KEY
```

首次部署时按提示设置 [workers.dev 子域名](https://developers.cloudflare.com/workers/configuration/routing/workers-dev/)。将部署输出的根地址用于看板，按[手机配置](#手机配置)填写上传地址。发送成功后，可用下方命令检查最近十条记录。

```powershell
npx wrangler@4 d1 execute ble-receiver --remote --command "SELECT * FROM advertisements ORDER BY id DESC LIMIT 10"
```

</details>

<details>
<summary>升级已有 Worker，保留原来的手机配置</summary>

1. 备份需要保留的数据。保留原来的 `DB` 绑定和 `INGEST_KEY`。在 D1 Console 执行 [schema.sql](receiver/schema.sql) 创建缺少的表或时间索引。
2. 如果使用控制台部署，在原 Worker 的 **Edit code** 中用 [worker.mjs](receiver/worker.mjs) 替换旧代码并发布。添加独立的 `VIEW_KEY` Secret，确认已配置 `*/5 * * * *` 定时触发器。
3. 如果使用 Wrangler 部署，在原配置中补齐[示例配置](receiver/wrangler.example.toml)中的 `[triggers]` 段，执行 `npx wrangler@4 deploy` 和 `npx wrangler@4 secret put VIEW_KEY`。无需再手动添加触发器。
4. 打开根地址验证看板登录。也可在 D1 Console 查询等待清理的记录数，并在 Worker 中查看定时任务的执行状态。

```sql
SELECT COUNT(*) AS expired FROM advertisements
WHERE received_at <= datetime('now', '-72 hours');
```

</details>

### 本地接收端

使用 [Quick Tunnels](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/) 临时测试，无需 Cloudflare 账号、自有域名或公网 IP。此方式只提供写入接口，**没有网页看板和自动清理**。电脑需要保持运行，隧道关闭后地址失效。

<details>
<summary>使用 Node.js 24 和 cloudflared 启动临时接收端</summary>

安装 [Node.js](https://nodejs.org/) 和 [cloudflared](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/downloads/)。在项目根目录打开 PowerShell，运行以下命令并保存输出的手机上传密钥。

```powershell
Set-Location receiver
$env:INGEST_KEY = node -p "require('node:crypto').randomBytes(32).toString('hex')"
$env:INGEST_KEY
node local.mjs
```

另开终端运行以下命令，保持两个进程运行。

```powershell
cloudflared tunnel --url http://127.0.0.1:8787
```

将输出的随机 HTTPS 地址加上 `/ingest` 填入手机。重启隧道后更新地址，重开终端后重新设置原密钥或同步更新手机密钥。接收端仅监听本机回环地址，数据保存在启动目录的 `advertisements.sqlite`。

在 `receiver` 目录查看最近十条记录。

```powershell
node -e "const db=new (require('node:sqlite').DatabaseSync)('advertisements.sqlite',{readOnly:true}); console.table(db.prepare('SELECT * FROM advertisements ORDER BY id DESC LIMIT 10').all())"
```

</details>

### 接入自定义 HTTPS 服务

手机向填写的 API URL 发送 `POST` 请求。自定义服务可自行指定路径。请求体使用 `application/json; charset=utf-8`，格式如下。

```json
{"mac":"AA:BB:CC:DD:EE:FF","data":"020106"}
```

- 填写 App ID 或 App Key 后，应用分别通过 `X-LC-Id` 和 `X-LC-Key` 发送。自定义无鉴权服务可留空这两项。
- 配套接收端只校验上传请求的 `X-LC-Key`。密钥需为 32–128 个无空格的可打印 ASCII 字符。请求体最多 4096 字节，广播为 1–1650 字节。
- 应用只允许 HTTPS，地址不能包含用户名、密码或 URL 片段。旧 HTTP 服务需先启用 HTTPS。

## 构建与验证

项目使用 JDK 17、AGP 9.5.3 内置 Kotlin 和 Gradle 9.6.0。编译及目标版本为 Android 17（API 37）。安装 Android SDK Platform 37.0、Build Tools 36.0.0 和 Node.js 24 后，在项目根目录运行以下命令。

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleRelease
node --test receiver/receiver.test.mjs
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。本地 Release 默认未签名，签名不同的 APK 无法覆盖安装。[GitHub Actions](.github/workflows/android-release.yml) 在推送到 `Nightly` 时上传构建产物，在推送 `v*.*.*` 标签时创建 Release。签名需要配置工作流引用的仓库密钥。

真机回归建议覆盖 Android 5、10/11、12/13 和 14–17，验证权限拒绝、关闭蓝牙、扫描点选、单次发送、锁屏跨两轮转发和从通知停止转发。
