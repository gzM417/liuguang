# 流光（HaloX）

唤醒语音助手时，在屏幕边缘点亮一圈**苹果风彩虹贴边跑马灯**：1.2 新增电源键位置光带压入、阻尼回弹撑开与彩虹白芯化开，随后沿两侧扩散并贴着屏幕边框流动；说话时光带跟着麦克风音量一大一小脉动，安静时变窄、流得慢但不停；助手答完 / 上滑关闭 / 切回桌面自动收回。

纯 Java + Android SDK 命令行工具链构建，**无 Gradle、无第三方依赖**。

## 支持品牌

| 品牌 | 助手 | 状态 |
| --- | --- | --- |
| 华为 / 荣耀 | 小艺 | ✅ 适配 |
| 小米 | 小爱同学 | ✅ 适配 |
| OPPO / 一加 / realme | Breeno | ✅ 适配 |
| 魅族 | Aicy | ✅ 适配 |
| 其它 | 系统 VoiceInteractionService | ✅ 通用兜底识别 |
| 三星 | Bixby | ⛔ 自带侧屏闪光（跑马灯），不适配 |
| vivo / iQOO | Jovi | ⛔ 自带跑马灯氛围光效，不适配 |

## 功能

- 彩虹贴边光：一维闭合色带 + 二维解析距离场，6 色梦幻色板，圆润高斯截面无硬边
- 1.2 按压入场：90ms 光带压入、阻尼回弹撑开、彩虹白芯晕染，400ms 沿电源键向两侧扩散
- 退出平滑淡出 + 硬移除兜底，上滑打断同步熄灭
- 麦克风音量驱动脉动（助手独占麦克风读到静音时自动退回面板声纹节奏）
- 后台常驻：独立前台保活服务 + 15 分钟周期 JobService + 开机自启接收器
- 进入软件自动弹防掉线设置面板，一键跳转无障碍 / 电池白名单 / 各品牌自启动页
- 白色现代风界面 + 捐赠页（微信赞赏码 / 自定义捐赠链接可配置）

## 构建

要求：JDK 17、Android SDK（`platforms/android-34`、`build-tools/34.0.0`）、python3 + Pillow（仅首次生成图标用）。

```bash
export ANDROID_SDK=/path/to/android-sdk
export JDK_HOME=/path/to/jdk17
./build.sh          # 产物默认复制到 ../环光X.apk，可用 OUT_APK 覆盖
```

- 图标：仓库不携带二进制 PNG，首次构建自动运行 `scripts/make_icon.py` 生成各密度 mipmap。
- 签名：仓库**不含任何密钥**。首次构建自动生成 `build/halox.keystore`（口令 android）。
  覆盖安装作者发布的官方包需要作者原始密钥；自行构建请卸载旧包后安装自己的签名版本。
- 捐赠配置：`app/src/main/res/values/strings.xml` 的 `donate_url` 填 http 链接即显示「打开捐赠页 / 复制链接」；
  把自己的收款码图片放为 `app/src/main/res/drawable/donate_qr.png` 即自动显示扫码捐赠。

## 目录结构

```
app/src/main/java/com/nebula/halox/
  EdgeAccessibilityService.java  无障碍服务：唤醒检测、会话退出状态机、麦克风能量、保活
  EdgeGlowView.java              光效内核：色带 + 距离场 + 动态宽度/流速/脉动
  MainActivity.java              主界面：状态、设置跳转、捐赠入口
  DemoActivity.java              演示页
  DonationActivity.java          捐赠页
  KeepAliveService.java          独立前台保活服务（掉线提醒通知）
  KeepAliveJobService.java       周期保活任务
  BootReceiver.java              开机 / 覆盖安装自启
app/src/main/res/                布局 / 白色主题 / 图标资源位
scripts/make_icon.py             程序化图标生成
build.sh                         命令行构建链
```

## 隐私

无网络权限、无统计、无上传。麦克风数据仅在本地实时计算音量幅度，不录音、不保存、不传输。

## 许可

MIT © 2026 AuroraB (gzM417)