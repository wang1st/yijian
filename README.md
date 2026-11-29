<div align="center">

<img src="docs/screenshots/gugu.png" width="120" alt="咕咕，信鸽吉祥物">

<h1 align="center">咕咕输入法</h1>

**把蹩脚英文打成地道中文，同时当你的私人英语老师。**

一个基于 [FlorisBoard](https://github.com/florisboard/florisboard) 改造的 Android 输入法

<sub>用咕咕输入法翻译时被纠正过的用法会记下来，按遗忘曲线重现。积累到一定量，学习报告发到你邮箱。</sub>

</div>

---

## 为什么做这个

翻遍应用商店，没有一款输入法会告诉你：**你刚才那句话，母语者不会这么说**。

它们要么纠正拼写，要么给你一个逐字直译的译文。但学习一门语言的瓶颈从来不是「拼对单词」，而是**不知道自然的说法长什么样**——于是每一句话都带着翻译腔。

咕咕输入法的做法是：你照常打字，它当场给你最地道的说法，然后把你的错误记下来，过几天换个场景再问你一遍。

<div align="center">
<img src="docs/screenshots/home.png" width="330" alt="首页：先告诉你最近在错什么，再给一个必须用到它的场景">
<br>
<sub>首页不是「今天要练 20 张卡片」，而是「让对方知道你指的是哪一个」<br>52 个原句都栽在冠词上</sub>
</div>

---

## 它怎么教你

四步，每步都贴着一个具体场景：

```
① 你说了一句英文，允许错
        ↓
② 当场指出问题 + 给出地道说法
        ↓
③ 错误按「用法」归类，不是按句子
   冠词 · 三单 · 间接疑问 · 比较级 …
        ↓
④ 过几天换个新场景，把这个用法再问一次
   同义表达算对；答错明天再来
```

<div align="center">
<img src="docs/screenshots/practice.png" width="330" alt="词块拼句练习">
<br>
<sub>练习不是选择题。点词拼句，AI 判断的是<b>「对方能不能听懂」</b>，不是「和参考答案逐字一致」</sub>
</div>

---

## 功能

### 输入即翻译

- 键入的英文直接显示在当前输入框，翻译前可以修改
- 点右下角的双对话框翻译键 → 模型返回中文译文
- 点选中文候选后，用译文替换原文
- 要继续写英文，点「保留原文」收起候选

### 私人英语老师

- 每句话都给**最地道的英文说法**（不是逐字直译）
- 拼写、语法、用词、表达问题逐条指出，说明规则
- 键盘输入场景下**不计较大小写和标点**——小写开头、缺逗号、`im`/`u`/`wanna` 都不算错
- 说对了但不够地道时，把更自然的说法收进「我的表达」语料库

### 语音输入

- **长按空格键说话**，松开自动识别（中英粤日韩等 20+ 语言自动判别）
- 录音时独占音频焦点，音乐视频自动暂停
- 语音模式下的批改会特别针对「不知道怎么用英文说」的情况

### 复习系统

| 入口 | 考什么 |
|---|---|
| **场景练习** | 给你一个必须用上某用法的新情境，点词拼句作答 |
| **练地道说法** | 这个意思，母语者会怎么说 |
| **我的表达** | 你积累过的所有地道说法，可浏览可复习 |
| **错误点** | 每个用法错了几次、最近有没有好转 |

### 学习报告

- 每句话自动记录：原句、规范版、问题分类
- 积累满 N 词（默认 200）自动生成报告并**发到你的邮箱**
- 报告是排版好的 PDF 附件：错误分布条形图、最需要练的 5 个点、逐句批改

---

## 技术栈

| 部分 | 实现 |
|---|---|
| 键盘底子 | FlorisBoard fork（Kotlin + Jetpack Compose，keyboard3 架构）|
| 翻译 | DeepSeek Chat API（OpenAI 兼容，可换任意兼容服务）|
| 语音识别 | DeepSeek `POST /v1/tools/asr`（16kHz PCM WAV）|
| 语音合成 | DeepSeek `POST /v1/tools/tts` |
| 练习存储 | SQLite（手势、场景、答题、排程） |
| 邮件 | 自研零依赖 SMTP 客户端（SSL/STARTTLS + AUTH LOGIN）|
| 报告 PDF | `android.graphics.pdf.PdfDocument` 手绘 A4 排版 |

### 模型交互的几个关键决策

**单句翻译不需要推理。** 实测 `deepseek-flash` 开启推理时延迟 2.0–2.9s、推理 token 吃掉 60–70% 预算，关掉后 0.9–1.2s 且质量无差。代码里通过 `thinking: {"type": "disabled"}` 关闭，并对不支持该参数的服务商自动降级重试。

**预算按句长动态计算**（`400 + 词数 × 40`，上限 3000），被截断时自动加倍重试，仍失败才报错——用户不该为模型的一次抽风买单。

**复习的调度不追求预测精度。** 多邻国用需要海量数据训练的 HLR 模型，我们只有自己的几百条记录，用的是 Leitner 阶梯配两条经验规则：最近几乎全对就直升高档（不必爬四级才承认学会了），反复出错的点保持短间隔（连对一次不代表掌握）。

**生成新题时不外传语料。** 调模型续出场景时，只发练习提示和上次结果类别，不发原始语料。

---

## 构建

### GitHub Actions（推荐）

推送到 `main` 即触发，产物在 Actions 页面的 Artifacts 里。

仓库需要在 Settings → Secrets 里配置（可选，不配则用 debug 签名）：

```
YIJIAN_KEYSTORE_BASE64   # base64 -w0 your.p12
```

签名密码通过环境变量传入，不写进仓库：

```bash
export YIJIAN_KEYSTORE=path/to/yijian.p12
export YIJIAN_STORE_PASSWORD=...
export YIJIAN_KEY_ALIAS=yijian
export YIJIAN_KEY_PASSWORD=...
./gradlew assembleDebug
```

### 本地

需要 JDK 17、Android SDK、CMake、Ninja：

```bash
./gradlew assembleDebug
# 产物: app/build/outputs/apk/debug/app-debug.apk
```

---

## 首次使用

1. 安装后把「咕咕输入法」设为默认输入法
2. 打开应用 → **AI 翻译** → 填 API Key（[platform.deepseek.com](https://platform.deepseek.com) 申请）
3. 打开「启用 AI 翻译」开关
4. 想要报告的话，在同一页填收件邮箱和 SMTP 信息
   - QQ 邮箱：`smtp.qq.com:465`，密码处填**授权码**（不是登录密码，在邮箱设置里生成）
5. 想在场景练习里用上自己的历史，在复习页导入个人练习库（一次性）

### 手势

| 操作 | 效果 |
|---|---|
| 长按空格 | 按住录音，松开发送识别 |
| 长按逗号 | 直接输入 `'` |
| 长按句号 | 直接输入 `?` |
| 带声调的 ā 键 | 开启或关闭拼音输入 |
| ↵ 回车键 | 多行输入框换行，单行输入框执行应用操作 |
| Shift | 只让下一个字母大写，再点一次取消 |
| 点候选 | 该译文上屏 |
| 「保留原文」 | 收起面板，保留输入框里的英文 |
| 「✕ 清除」 | 全部丢弃 |

---

## 隐私

- API Key、邮件密码存储在本机应用私有目录
- 练习记录、错误点、个人练习库全部本地存储，不上传
- 调用翻译/语音/出题时，只发送当前句子和必要的上下文，不发历史记录
- 没有账号系统，没有统计上报

---

## 已知限制

- 只有 Android，没有 iOS 版
- 依赖 DeepSeek 的 API 格式，换服务商需要兼容 OpenAI Chat Completions
- 场景练习的判分依赖模型，网络不通时只能本地做纯文本比对
- 学习报告的邮件功能需要自己配 SMTP，没有内置服务

---

## 许可证

**个人与非商业使用许可（Non-Commercial License）** —— 见 [LICENSE](LICENSE)。

简单说：可以随便用、随便改、随便分享，但不能拿它赚钱。底层的 FlorisBoard 代码遵循 Apache License 2.0，本项目的修改部分在上游许可基础上增加了商业使用限制。

---

<div align="center">

## 致谢

[FlorisBoard](https://github.com/florisboard/florisboard) · [DeepSeek](https://www.deepseek.com)

<img src="docs/screenshots/gugu.png" width="60" alt="咕咕">

<sub>咕咕，负责在两个语言之间来回送信</sub>

</div>
