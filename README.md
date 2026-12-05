<h1 align="center">Mi Recorder Enhancer</h1>

English | [简体中文](README.zh-CN.md)

## ✨ Features

- Conditional filtering
  - Storage location: local, synced, or cloud-only
  - Source app: choose from apps in your recording library (e.g., WeChat or Tencent Meeting)
  - Duration: less than or at least any number of seconds
  - Date: any date range
  - Transcription status: transcribed or not transcribed
- Transcribe or delete text for one or more recordings at once. When transcribing, you can skip or re-transcribe recordings that already have a transcript.
- When transcription tasks are active or queued, choose “Cancel all transcription tasks” from the filter menu.

## 📥 Installation

Download the APK from the [latest GitHub release](https://github.com/jasongzy/MiRecorderEnhancer/releases/latest).

- Android 13 or newer
- LSPosed with modern Xposed API support
- Xiaomi Recorder: the module detects which features are available in the installed version. Verified on `7.8.9.9` and `8.2.0-99d630057`.

Enable Mi Recorder Enhancer in LSPosed, then restart Xiaomi Recorder. The module declares `com.android.soundrecorder` as its static scope.
