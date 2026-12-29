# B01 候选版本验收汇总与 B02 持续集成

集成人员在包根运行 B01。传入受测提交、项目计划、自动报告和人工复验记录。每个文件都要写本次版本。命令将结构化明细和按客户流程汇总的 Markdown 草稿写入指定路径；重复运行覆盖同一输出。

```sh
python automation/acceptance.py --plan automation/low-altitude-ci.json --version 本次受测提交 --report 本轮R结果.json --report 本轮JUnit主套件.json --report 本轮JUnit目标专库.json --report 本轮JUnit独立专库.json --report 本轮独立复验.json --output candidate.json --markdown candidate.md
```

R22 是 D10 人工上报时间与排序回归，R25 是 D19 证据详情定位回归。命令接受 `regressions/run.py --output ... --version ...` 的原生报告。三组 JUnit 与两个手工项已在 `low-altitude-ci.json` 分列；独立复验的 HTML 和下载物均须存在。缺少本次报告、旧版本、训练报告、同编号不同结果会显示待核对原因。Json 保留各条来源、失败与跳过的用例及原因。默认仅生成草稿；`--fail-on-failed` 使已证实失败返回非零，`--require-passed R22` 使必过项未通过返回非零。发布由项目负责人决定。

**项目 CI。** 仓库的 `.github/workflows/backend-ci.yml` 在涉及服务端、首批回归、自动化工具或该工作流的 PR 与 main 推送上运行。三个既有 Maven 命令分别由 `junit_step.py` 采集实际重写或新生成的 JUnit XML。这样后一个专库运行不会覆盖前一个运行的统计。运行失败、错误、跳过和通过分别计数；命令成功但没有新用例会返回受阻。跨库重复运行同一测试按各命令分别展示。后续步骤即使前步失败也出摘要，取消的工作流不会产生完整报告。

CI 调用 R22/R25，记录受测提交与本次操作。R22 在后端仓中必须通过，R25 需要匹配版本的业务前端、依赖及浏览器。只检出后端时应保留 R25 的受阻状态。同版本的本地双仓复验可另作独立报告，提供实际受测提交组合和复验环境。合并同一编号有冲突时会保留两方证据，负责人核对后重新选择本次批次。

**单独验证工具。** 在包根运行 `python -B -m unittest discover -s automation -p test_automation.py`。测试使用临时夹具走真实子进程，覆盖旧 JUnit、失败、跳过、缺前端、虚报下载成功、独立人工证据、不同版本与重复输入。

通用模板与独立训练样例在 `templates/automation/`。低空项目的历史输入与已生成草稿在 `examples/automation/`。
