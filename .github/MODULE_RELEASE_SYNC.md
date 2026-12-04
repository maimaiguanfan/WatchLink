# 自动同步 LSPosed 模块仓库

同步任务在 **maimaiguanfan/WatchLink** 的 GitHub Actions 运行，通过 Releases API 发布到 `Xposed-Modules-Repo/io.github.maimaiguanfan.watchlink`。目标组织禁用 Actions 不影响此方式；目标组织仍须允许所选令牌访问其 Releases API。

## 一次性配置

1. 创建能够向目标模块仓库发布 Release 的个人访问令牌。
   - 如果你是 Xposed-Modules-Repo 的外部协作者，使用 [Personal access token (classic)](https://github.com/settings/tokens/new)，只勾选 `public_repo`，设置合适的有效期。不需要 `workflow`、`admin:org` 或完整 `repo` 权限。
   - 如果你是组织成员且可以在 Fine-grained token 中选择该组织与目标仓库，可仅选择 `io.github.maimaiguanfan.watchlink`，授予 **Contents: Read and write**；按组织要求完成审批。
   - GitHub 官方说明：[外部协作者的令牌限制](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens#fine-grained-personal-access-tokens-limitations)、[`public_repo` 权限](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/scopes-for-oauth-apps#available-scopes)。若组织同时禁止此令牌类型访问，需使用组织允许的凭据，不能靠换执行位置解决认证限制。
2. 在[源码仓库的 Actions Secrets](https://github.com/maimaiguanfan/WatchLink/settings/secrets/actions) 新增 Repository secret：
   - Name：`MODULES_REPO_TOKEN`
   - Secret：上一步的令牌值。不要将令牌写入仓库或聊天。
3. 打开 [Sync LSPosed module release](https://github.com/maimaiguanfan/WatchLink/actions/workflows/sync-module-release.yml)，选择 **Run workflow**，默认参数即可检查新版本并验证令牌账户对目标仓库的写权限。尚无新版本时会跳过已同步版本；实际发布权限在首个新版本上传时验证。

源码仓库自带的 `GITHUB_TOKEN` 只能操作源码仓库，不能替代 `MODULES_REPO_TOKEN`。脚本使用前者读取源码 Release，后者访问目标仓库；公开附件下载不附带任何令牌。

## 日常发布

在源码仓库发布 Release，并附上正式签名 APK 即可：

- `release: published` 触发同步，最多等待 10 分钟，直到 Release 与附件至少 5 分钟未修改。
- 每 15 分钟执行一次补偿检查，处理延迟上传的 APK、失败重试和遗漏事件；GitHub 调度可能延后。
- 使用源码仓库自身 `GITHUB_TOKEN` 创建的 Release 通常不会触发新的 `release` 工作流，这时仍由定时检查同步。若以后增加构建发布工作流，可在该流程中显式调用同步脚本。
- 支持正式版与预发布版；草稿和未上传 APK 的 Release 暂不处理。
- 从 APK Manifest 校验包名及版本，目标 Tag 为 `versionCode-versionName`，标题为 `versionName`。
- 原样保留更新日志，附加一个不可见的同步标记，并复制所有手动上传的附件；不复制 GitHub 自动生成的源码归档，也不改动目标 README / SUMMARY。
- 下载校验大小和 GitHub 提供的 SHA-256；创建目标草稿、上传完所有附件后再公开发布。中断后继续自动化创建的草稿，不覆盖已发布版本。
- 默认从 `2026-12-04T02:01:24Z`（`0.76.4`）起同步；已有手动发布版本通过附件校验值识别并跳过。修复包应发布新版本，不替换旧 Release 附件。

手动运行时：`source_tag` 留空表示检查所有新版本，填写源码 Tag 则只同步该版本（也可补发历史版本）；`dry_run` 只验证，不发布且不要求配置目标令牌。推送同步脚本只运行测试与只读检查，不发布 Release。

公开仓库连续 60 天没有活动时，GitHub 可能自动停用定时工作流；在 Actions 页面重新启用即可。令牌到期后需更新 `MODULES_REPO_TOKEN`。

## 本地检查

```bash
python3 -m unittest discover -s .github/scripts -p 'test_*.py' -v
python3 .github/scripts/sync_releases.py --dry-run
```

需要 Python 3、Git 和 Android SDK 的 `aapt`。可通过 `AAPT` 指定完整路径，否则从 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 的 build-tools 查找。
