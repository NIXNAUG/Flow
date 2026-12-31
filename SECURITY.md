# Security

English | [中文](#中文) | [Back to README](README.md)

## Supported Versions

Only the [latest release](https://github.com/NIXNAUG/Flow/releases/latest) receives security fixes.

## Reporting a Vulnerability

**Do not post the details in a public issue.** Open the [Security tab](https://github.com/NIXNAUG/Flow/security) and choose **Report a vulnerability**. Only you and the maintainer can see the report.

If that button is not available, open an issue that says only that you have a security report, without any details, and wait for the maintainer to arrange a private channel.

Include:

- The Flow version, and the system and its version
- What an attacker could do, and what they would need first
- Steps to reproduce, with subscription URLs, static IP addresses, and credentials removed

Flow is maintained by volunteers, so there is no guaranteed response time. Please allow a reasonable time for a fix before publishing the details.

## What Counts

For example:

- Traffic that leaves outside the chain in a case the README says is covered
- Another app, website, or user on the device controlling Flow or reading its credentials
- Installing an update that did not come from this repository

The [documented limits](README.md#fail-closed-what-it-covers) are not vulnerabilities. Report problems in mihomo or other components to those projects as well.

## Verifying Downloads

See [Download and Verify](README.md#download-and-verify).

---

## 中文

[English](#security) | [返回 README](README_ZH.md)

### 支持的版本

只有 [最新版](https://github.com/NIXNAUG/Flow/releases/latest) 会得到安全修复。

### 报告漏洞

**不要把细节发在公开 Issue 里。** 打开 [Security 页面](https://github.com/NIXNAUG/Flow/security)，点「Report a vulnerability」。只有你和维护者能看到报告。

没有这个按钮时，请开一个 Issue，只写「有安全问题要报告」，不写任何细节，等维护者安排私下联系的方式。

请写明：

- Flow 的版本，系统和系统版本
- 攻击者能做到什么，需要什么前提
- 复现步骤。先去掉订阅链接、静态 IP 地址、用户名和密码

Flow 由志愿者维护，不保证回复时间。公开细节前，请留出合理的修复时间。

### 哪些算漏洞

例如：

- README 里写明受保护的情况下，流量没有走链路
- 设备上的其他应用、网站或用户能控制 Flow，或读到里面的账号密码
- 安装了不是来自本仓库的更新

[已经写明的边界](README_ZH.md#断线保护fail-closed的边界) 不算漏洞。mihomo 或其他组件的问题，请同时报告给对应的项目。

### 核对下载的文件

见 [下载与验证](README_ZH.md#下载与验证)。

中英文内容不一致时，以英文版为准。
