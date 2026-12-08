# 网易云听歌识曲接口说明（净室文档）

这份文档只记录**接口事实**：地址、参数、声纹的计算步骤和二进制格式、返回字段。
来源：阅读 Akiyama-25/Ame-Player（GPL-3.0）的识曲实现整理而成，**不含其代码**；它自述兼容网易云官方浏览器扩展的 `afp.wasm`（`shazam_v2`）。
NEKOPLAY 的 `AudioPrint.kt` / `AudioMatch.kt` 只依据本文档编写。

## 接口

- `POST https://interface.music.163.com/api/music/audio/match`，`application/x-www-form-urlencoded`，不需要登录
- 参数：

| 参数 | 值 |
|---|---|
| `sessionId` | 一次识别的会话标识，随机 UUID；同一次录音的多次尝试用同一个 |
| `algorithmCode` | `shazam_v2` |
| `duration` | 整数秒，只能是 2、3、4、6、9、12、15 之一 |
| `rawdata` | 声纹，Base64 文本（见下） |
| `times` | 第几次尝试，从 1 开始 |
| `decrypt` | `1` |

- 请求头：官方扩展带 `Origin: chrome-extension://pgphbbekcgpfaekhcbjamjjkegcclhhd` 和桌面 Chrome 的 `User-Agent`
- 返回：`{ code, message?, data: { result: [ { song, startTime, score? } ] } }`
  - `song` 是网易云的歌曲对象：`id`、`name`、`ar` 或 `artists`（数组，取 `name`）、`al` 或 `album`（`name`、`picUrl`）、`dt` 或 `duration`（毫秒）
  - `startTime`：片段在原曲里的位置（毫秒）
  - 没有命中时 `result` 为空数组

## 时长

- 声纹里写的实际时长要落在 `duration ± 1` 秒以内，`duration` 只能取上面几档
- 少于 1 秒不能识别；超过 16 秒只取前 16 秒，按 15 报

## 声纹计算

1. **重采样**：转单声道，线性插值到 8000 Hz
2. **分帧**：帧长 2048，帧移 160（20 ms）；帧数 = 1 + (样本数 − 2048) / 160（整除）
3. **加窗**：对称 Hamming 窗 `0.54 − 0.46·cos(2πi / 2047)`
4. **频谱**：2048 点 FFT，取第 25 到 1023 个频点（约 100–4000 Hz，共 999 个），每点取幅度 `|X|`
5. **对数**：`ln(max(幅度, 1.119209287026024e-6))`，再减去整张谱（所有频点 × 所有帧）的平均值
6. **找峰**，三步：
   1. **局部极大**：每个频点按帧从前往后扫，以它为中心的 3×3 邻域（频点 ±1、帧 ±1，越界截断）里没有严格更大的值就算候选；命中后跳过下一帧（帧号 +2），没命中帧号 +1
   2. **去噪**：候选值必须大于 0；再取它周围频点 ±10、帧 ±5（越界截断）的平均值 m，满足 `m > 2` 或 `值 − m > 1` 才保留
   3. **竞争抑制**：周围频点 ±30、帧 ±8（越界截断）里没有严格更大的值才保留
7. **排序**：按帧号、再按频点号升序；输出的频点号是原 FFT 频点号（即上面的下标 + 25）

## 二进制格式（小端）

| 字段 | 类型 |
|---|---|
| 版本串长度 23 | int32 |
| `hyai_1.2.0_client_1.0.0` | ASCII |
| 0 | int32 |
| 0 | float32 |
| 实际时长（秒） | float32 |
| `FPVER` | ASCII |
| 版本串长度 23 | int32 |
| `hyai_1.2.0_client_1.0.0` | ASCII |
| `Peak` | ASCII |
| 峰值个数 | int32 |
| 每个峰值：频点号、帧号、对数幅度 | int32、int32、float32 |

然后依次：

1. zlib 封装（RFC 1950）；参考实现用 level 6 压缩，任何合法的 zlib 流都可以
2. AES-128-ECB，PKCS#7 填充，密钥是 ASCII 字符串 `4B97221F27F02907`
3. 标准 Base64（带 `=` 填充），作为 `rawdata`
