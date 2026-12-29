# 内大课表（IMU Schedule）

> 方便个人自用开发的开源内大课表软件，解决了市面上的课表软件的痛点:轻量级、零广告、纯离线（仅约 87 KB）,主要是专门适配内大。
> 安装包仅约 **87 KB**，无任何第三方 SDK、无数据上报、零 Gradle 依赖。
> 个人非官方开源工具，与内蒙古大学无隶属或授权关系

## 核心特性

- **120Hz 双手感周课表**：支持「丝滑连滑」与「零闪跟手」两种翻页手感、高刷屏自适应、单双周标识（标准/置底/隐藏）、非本周课程显示、多课重叠折叠查看。
- **今日课表 & 考试倒计时**：支持昨/今/明三日切换、实时「上课中 / X分钟后」状态提示，以及考试地点、座位号与倒计时管理。
- **直连内大教务一键导入**：内置隔离浏览器，直连 `jwxt.imu.edu.cn` 本地解析当前/往期学期课表与期末考试时间轴，自动识别开学周次。
- **内大校历离线缓存**：直连教务处官网（`uaa.imu.edu.cn`）自动同步最新校历并缓存至本地私有目录，支持双指缩放、横屏旋转、手势下拉关闭以及单个缓存删除。
- **多课表与高度个性化**：支持多学期课表切换、清透彩卡/莫兰迪配色、自定义相册壁纸、背景虚化与柔化蒙版、卡片圆角/高度/宽度/不透明度实时预览。
- **开放导入导出**：支持导出标准 `.ics`（含 `Asia/Shanghai` 时区定义）至手机系统日历；支持 **脱敏分享课表**（自动剔除壁纸照片、考试座位与个人备注）及 **完整 JSON 备份**。

## 隐私与安全设计

本项目将学生账号与个人日程隐私放在首位：

1. **主界面完全离线**：主页面启用严格 CSP（`default-src 'none'; connect-src 'none'`）与原生层请求拦截，零第三方追踪、零统计埋点、零中转服务器。
2. **教务导入全程隔离加密**：
   - 仅允许通过 HTTPS 访问内大官方域名（`*.imu.edu.cn`），双重校验 URL 防止解析绕过，禁用混合内容并拒绝非法 SSL 证书；
   - 登录页强制开启 `FLAG_SECURE` 防录屏/防后台缩略图泄露，禁用系统与第三方输入法自动填充；
   - 提取脚本使用一次性随机 `UUID nonce` 校验，防止恶意脚本伪造桥接调用；
   - **切出 App 后台、退出或冷启动时自动彻底销毁教务 Cookie、HTTP 认证凭据及 `*.imu.edu.cn` 的 WebStorage**（不影响本地离线课表），同时提供一键手动清除入口。
3. **本地数据与分享保护**：
   - `android:allowBackup="false"` 防止系统/ADB 备份提取私有数据；
   - 导出 JSON 时提供「脱敏分享」模式，防止分享课表给同学时意外泄露私人相册壁纸和考场座位号；
   - 「我的」页面提供可选的 **隐私防截屏保护** 开关，按需防录屏与后台预览泄露；
   - 使用 `d8 --release` 正式模式编译，剥离调试符号。

## 目录结构

```text
imu-schedule/
├── AndroidManifest.xml                  # 应用清单（仅申请 INTERNET 权限）
├── build.py                             # 零 Gradle 独立 Android APK 构建脚本
├── assets/
│   └── index.html                       # 离线前端主页面与交互逻辑
├── res/
│   ├── mipmap-{xxhdpi,xxxhdpi}/         # 应用图标
│   ├── values/styles.xml                # 浅色无顶栏主题
│   └── xml/network_security_config.xml  # 网络安全配置
├── src/cn/imu/schedule/
│   ├── MainActivity.java                # 主容器 WebView 与 JS 桥接
│   ├── JwxtImportActivity.java          # 隔离教务导入页面与提取器
│   └── SchoolCalendarSync.java          # 内大官网校历同步与离线缓存
└── .github/workflows/build-android.yml  # GitHub Actions 云端自动构建
```

## 构建指南

### 方式一：GitHub Actions 云端一键构建（推荐）

Fork 本仓库后，在仓库 **Actions** 页面启用并运行 **Build Android APK** 即可自动编译出 APK。

如需使用你自己的固定签名证书（便于后续版本直接覆盖安装），可在仓库 `Settings → Secrets and variables → Actions` 中配置以下 4 项 Secret（未配置时自动生成临时发布签名）：

| Secret 名称 | 说明 |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | `.jks` / `.keystore` 文件的 Base64 编码内容 |
| `SIGNING_KEY_ALIAS` | 密钥别名 |
| `SIGNING_STORE_PASS` | Keystore 密码 |
| `SIGNING_KEY_PASS` | Key 密码 |

### 方式二：本地构建

环境要求：JDK 17+、Android SDK（`platforms;android-34`、`build-tools;34.0.0`）、Python 3.9+。

```bash
export ANDROID_HOME=/path/to/android-sdk
python3 build.py
```

构建完成后，已对齐并完成 V1+V2+V3 签名的 APK 将输出在 `build/` 目录。

## 共同作者

- **FFCDC2677** — 项目发起人、产品设计与核心开发
- **Antigravity** — 代码审计、隐私安全加固、性能优化与工程化构建协助

## 免责声明

本项目为内蒙古大学学生社区自发开源工具，**非内蒙古大学官方出品**。软件仅在用户主动操作时直连内蒙古大学官方教务与教务处域名（`*.imu.edu.cn`），所有课表、考试与校历数据均仅存储于用户手机本地，请合理合规使用。

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
