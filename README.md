# 内大课表（IMU Schedule）

一个方便个人自用开发的内蒙古大学 Android 课表小工具，无广告、本地离线使用，安装包约 87 KB。

> 说明：个人非官方开源项目，与内蒙古大学无隶属或授权关系。

## 主要功能

- **周课表**：支持左右滑动切周（提供两种滑动手感可选）、单双周标识、显示/隐藏非本周课程与周末、多节重叠课程点击查看。
- **今日课表与考试提醒**：支持查看昨/今/明三日课程和上课状态提示，可记录考试时间、考场和座位号并显示倒计时。
- **教务导入**：内置页面直连内大教务系统（`jwxt.imu.edu.cn`），在手机本地解析当前或往期学期的课表与考试安排，不经过第三方服务器。
- **校历查看**：可从教务处官网（`uaa.imu.edu.cn`）同步校历图片并缓存在本地，支持缩放、横屏查看与手动删除缓存。
- **多课表与外观设置**：支持切换多学期课表，自定义配色风格、壁纸、卡片圆角/高度/宽度和透明度。
- **导入导出**：支持导出 `.ics` 文件到手机系统日历，支持 JSON 完整备份，也提供不含壁纸与考场信息的分享导出。

## 联网与本地数据说明

- **仅在主动操作时联网**：主界面本身不联网、无统计和第三方 SDK；只有点击「教务导入」或「同步校历」时才会直连内大官方域名（`*.imu.edu.cn`）。
- **教务登录态清理**：教务导入页开启了防截屏与禁用自动填充，并在退出、切后台或重新启动时自动清理教务相关 Cookie 与缓存（不影响本地保存的课表），设置页也提供手动清除按钮。
- **数据仅存本地**：所有课表、考试和校历均保存在手机本地，关闭了系统 `allowBackup`，设置页提供可选的防截屏开关。

## 目录结构

```text
imu-schedule/
├── AndroidManifest.xml                  # 应用清单（仅声明 INTERNET 权限）
├── build.py                             # 独立构建脚本（不依赖 Gradle）
├── assets/
│   └── index.html                       # 前端页面与交互逻辑
├── res/
│   ├── mipmap-{xxhdpi,xxxhdpi}/         # 应用图标
│   ├── values/styles.xml                # 主题配置
│   └── xml/network_security_config.xml  # 网络安全配置
├── src/cn/imu/schedule/
│   ├── MainActivity.java                # 主 WebView 容器与桥接
│   ├── JwxtImportActivity.java          # 教务导入页与数据解析
│   └── SchoolCalendarSync.java          # 校历同步与本地缓存
└── .github/workflows/build-android.yml  # GitHub Actions 自动构建配置
```

## 安装与构建

### 直接安装

前往 [Releases](https://github.com/FFCDC2677/imu-schedule/releases) 下载最新 APK 安装即可。

### GitHub Actions 云端构建

Fork 仓库后，在 **Actions** 页面运行 **Build Android APK** 即可打包。如需使用固定签名以便后续覆盖安装，可在仓库 `Settings → Secrets and variables → Actions` 中添加以下 4 项 Secret（不配置则使用临时签名）：

| Secret 名称 | 说明 |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | `.jks` / `.keystore` 的 Base64 编码 |
| `SIGNING_KEY_ALIAS` | 密钥别名 |
| `SIGNING_STORE_PASS` | Keystore 密码 |
| `SIGNING_KEY_PASS` | Key 密码 |

### 本地构建

需要 JDK 17+、Android SDK（`platforms;android-34`、`build-tools;34.0.0`）和 Python 3.9+：

```bash
export ANDROID_HOME=/path/to/android-sdk
python3 build.py
```

生成的 APK 位于 `build/` 目录。

## 作者

- **FFCDC2677**
- **Antigravity / Gemini**（辅助开发与维护）

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
