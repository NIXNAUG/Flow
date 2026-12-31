# Contributing

English | [中文](#中文) | [Back to README](README.md)

## Reporting Problems

Search the existing [issues](https://github.com/NIXNAUG/Flow/issues) first, then open a new one with:

- Your system and its version, and the Flow version
- The steps to reproduce, what you expected, and what happened
- The exact message shown, and the log if there is one

**Remove subscription URLs, node addresses, static IP addresses, usernames, and passwords first.** Issues are public. Report vulnerabilities [privately](SECURITY.md) instead.

Requests for nodes, subscriptions, or provider recommendations will be closed.

## Pull Requests

1. For anything larger than a small fix, open an issue first to agree on the approach.
2. Keep each pull request to one topic.
3. Run the [tests](docs/building.md#tests) and say which systems you tried it on.
4. If you change a feature, a default, network activity, or a third-party component, update these in the same pull request: `README.md`, `README_ZH.md`, and, where they apply, `PRIVACY.md` and `assets/THIRD_PARTY.txt`.

Keep in mind:

- `assets/index.html` is shared by Android, Windows, and macOS. Check a change on all three.
- `Pairing.java` and `ProxyService.java` on Android, and `measure.go` and `engine.go` on desktop, follow the same rules. Change both sides.
- When the chain is down, traffic must be blocked, never sent directly. Changes that weaken this will not be accepted.
- `TestGolden` compares the generated core configuration. If it fails, explain in the pull request why the configuration has to change.
- Do not add built-in nodes, test subscriptions, or provider links. In examples and screenshots, use reserved addresses such as `203.0.113.x`.

By contributing, you agree that your work is released under [GPL-3.0](LICENSE).

---

## 中文

[English](#contributing) | [返回 README](README_ZH.md)

### 反馈问题

先搜索已有的 [Issue](https://github.com/NIXNAUG/Flow/issues)，没有再新建，并写明：

- 系统和系统版本，Flow 的版本
- 操作步骤、你预期的结果和实际的结果
- 界面上提示的原文，有日志的附上日志

**先去掉订阅链接、节点地址、静态 IP 地址、用户名和密码。** Issue 是公开的。安全漏洞请 [私下报告](SECURITY.md#中文)。

索要节点、订阅或服务商推荐的 Issue 会被关闭。

### 提交 Pull Request

1. 除了小修改，先开 Issue 商量好做法。
2. 一个 Pull Request 只做一件事。
3. 运行 [测试](docs/zh/building.md#测试)，并说明在哪些系统上试过。
4. 改动了功能、默认值、联网行为或第三方组件时，在同一个 Pull Request 里更新 `README.md` 和 `README_ZH.md`；涉及到的话，还要更新 `PRIVACY.md` 和 `assets/THIRD_PARTY.txt`。

请注意：

- `assets/index.html` 由安卓、Windows 和 Mac 共用，改动后三个平台都要看一遍。
- 安卓的 `Pairing.java`、`ProxyService.java` 和电脑版的 `measure.go`、`engine.go` 遵循同一套规则，两边要一起改。
- 链路断开时必须拦住流量，不能直连。削弱这一点的改动不会被接受。
- `TestGolden` 会比对生成的核心配置。没通过时，请在 Pull Request 里说明为什么必须改配置。
- 不要加入内置节点、测试订阅或服务商链接。示例和截图使用保留地址，例如 `203.0.113.x`。

提交贡献，即表示你同意以 [GPL-3.0](LICENSE) 许可发布它。

中英文内容不一致时，以英文版为准。
