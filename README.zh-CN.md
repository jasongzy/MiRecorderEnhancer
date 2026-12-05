<h1 align="center">小米录音机增强</h1>

[English](README.md) | 简体中文

## ✨ 功能

- 条件筛选
  - 位置：本地、已同步或仅云端
  - 来源应用：从录音库中实际出现的应用中选择（例如微信、腾讯会议）
  - 时长：少于或不少于任意秒数
  - 日期：任意日期范围
  - 语音转写状态：已转写或未转写
- 对单条或多条录音批量执行「转文字」（已有转写结果的录音可选择重新转写或跳过）或「删除文字」
- 有转写任务时，可在筛选菜单中选择「取消全部转写任务」

## 📥 安装

从 [GitHub Release](https://github.com/jasongzy/MiRecorderEnhancer/releases/latest) 下载 APK。

- Android 13 或更高版本
- 支持现代 Xposed API 的 LSPosed 环境
- 小米录音机：按实际情况识别当前版本可用的功能。已在 `7.8.9.9` 和 `8.2.0-99d630057` 上验证。

安装后，在 LSPosed 中启用“小米录音机增强”并重启小米录音机。模块静态作用域为 `com.android.soundrecorder`。
