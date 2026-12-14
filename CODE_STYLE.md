# 代码风格说明

## 关于 PR #1 的「格式化噪音」

审查 PR #1（代码优化，Yejdhi 提交）时，曾怀疑 `UpdateManager.java` 的
969 行改动里大部分是编辑器格式化噪音，考虑过还原。

**结论：不还原。** 逐段读过之后，那些改动虽然表面看是缩进和换行，但
修的是真问题：

1. **tab 与空格混用**。原文件里 `parseUpdateResponse` 的 `for` 循环体
   用的是 tab，外层的 `changelog` 分支用的是空格。同一个方法里两种缩进，
   编辑器和 IDE 显示都不一致。PR 统一成了 4 空格。

2. **缩进错位**。原 `changelog` 的 if/else 分支比外层 `try` 多缩了一级，
   读起来像是嵌套在别处。这是真错位，不是风格偏好。

3. **注释掉的换行**。`sanitizeVersion` 的 javadoc 里有一行注释以 `"` 开头
   顶格，破坏了 javadoc 结构。PR 把它并回 `*` 行。

还原这些改动会让代码回到 tab/空格混用、缩进错位的状态，比现在差。

## 那 969 行里真正要小心的是什么

不是格式，而是同一批 diff 里夹带的**实质重构**：

- `Activity` → `AppCompatActivity`（主题已同步为 `Theme.AppCompat.DayNight`）
- `findViewById` → ViewBinding（`ActivityMainBinding`）
- `ApkProcessor` 拆出 `SignatureManager` / `ManifestPatcher` / `DexUtils`
- `AppLocale` → `utils.LanguageUtils`

这些是行为相关的，改错了会崩。审查时应该看这些，而不是被缩进量劝退。

## 提交习惯

- 不要用编辑器「格式化整个文件」然后提交。真要做，单独一个 commit，
  message 说明这是纯格式化，方便 review 时用 `git diff -w` 跳过。
- 本次 PR 把格式化和重构混在同一个 commit 里，是它难以审查的主要原因。
