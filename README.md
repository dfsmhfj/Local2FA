# Local2FA

一个离线运行的 Windows 账号管理器与 TOTP 计算器。Rust 和 Java 是两套独立实现，可以打开同一份加密账号库。

| 版本 | 运行条件 | 界面 |
| --- | --- | --- |
| `Local2FA-Rust.exe` | 64 位 Windows 10 或 11 | 原生 Win32，选中一条记录后操作 |
| `Local2FA-Java.exe` | 64 位 Windows 和 Java 21 或更高版本 | Swing 和 FlatLaf，每条记录有独立按钮 |

## 开始使用

1. 打开任一版本，设置一个至少 12 个字符的独立主密码。主密码无法找回，请妥善保管。
2. 在「账号管理」中点击「添加账号」。按**账号、密码、2FA 密钥、邮箱验证码获取链接**的顺序分栏填写。最后还可以加一个方便搜索的名称。
3. 保存后可以按 Ctrl + F 搜索。点击「复制验证码」可直接复制当前 6 位数字。按「查看」最多显示 8 秒，换码时会提前隐藏。
4. 离开时按 Ctrl + L 锁定。5 分钟无操作或切换到「临时计算」也会锁定。请先保存编辑。
5. 定期导出 `.2fav` 加密备份。首次使用时可直接恢复，已有账号库时可解锁后合并导入。导入会保留已有记录，跳过所有字段完全相同的记录。

请仅管理自己有权使用的账号。邮箱链接按敏感字段处理，只支持保存、查看和复制。程序不会打开链接、收取邮件、自动登录或上传账号。临时计算无需创建账号库，输入的密钥不会写入账号库。

## TOTP

支持 Base32 密钥及 `otpauth://totp/` 链接。使用 HMAC-SHA-1、6 位数字、30 秒周期。Base32 可以混用大小写、空格和连字符。生成结果依赖设备时间。

临时计算只取链接的 `secret` 参数作为密钥，对其他算法或周期给出提示。账号库拒绝保存标有不兼容参数的链接，避免日后生成错误的验证码。请勿使用短信验证码或一次性的 6 位数字作为密钥。

## 账号库和安全边界

- 两个版本都将账号库保存在 `%LOCALAPPDATA%\Local2FA\accounts.2fav`。移动程序文件不会迁移账号库。换电脑前请先导出备份。
- 主密码在本机通过 PBKDF2-HMAC-SHA-256 派生 256 位密钥，使用 600,000 次迭代和 16 字节随机盐。账号字段、名称与链接整体使用 AES-256-GCM 加密。每次保存生成新的 12 字节随机 nonce。
- 写入使用同目录的临时密文文件、互斥文件锁和替换操作。若旧窗口的快照已经过期，保存会被拒绝。请重新锁定并解锁以读取最新数据。
- 改主密码后请重新备份。旧备份仍可用旧主密码解密。请勿上传真实账号库、备份、密钥、验证码或含有凭据的截图。
- 账号密码和第二因素保存在同一个库中。能解锁账号库的人可以同时取得两者。高价值账号建议把第二因素保存在另一台独立设备上。
- 运行时解密的数据会出现在进程内存中。复制会写入系统剪贴板，锁定不会清除剪贴板或其历史。应用不能防范被控制的设备、恶意软件、屏幕录制或已解锁状态下的本机访问。本项目未经独立安全审计。

## 从源码构建

在 Windows PowerShell 或 PowerShell 7 中进入仓库根目录。首次构建需要联网获取编译依赖，成品运行时可离线使用。

- Rust 版需要 Windows x64 Rust 工具链（Rust 1.89 或以上）和对应的链接器。使用 MSVC 工具链时建议在 Visual Studio 开发者 PowerShell 中运行。GNU 版本需要 MinGW-w64 的编译工具。
- Java 版需要 64 位 JDK 21 或以上版本。`java`、`javac` 和 `jar` 应在 PATH 中。脚本从 Maven Central 获取 FlatLaf、Launch4j 及构建依赖，并核对 SHA-256。
- 两版都构建时，脚本还会生成临时测试账号库，执行 Java 写入、Rust 读取和修改、Java 再次读取的互操作测试。

```powershell
.\build.ps1 -Edition rust
.\build.ps1 -Edition java
.\build.ps1 -Edition all
```

在 `dist` 文件夹取用程序。Rust 版也可以在 `rust` 目录运行 `cargo test --locked` 和 `cargo build --release --locked`。直接使用 Cargo 构建不包含自定义图标。跨语言测试由完整构建流程单独调用。

## 文件格式 v1

所有整数使用大端序。前 36 字节是经过认证的公开头部，并作为 GCM 附加认证数据。头部之后是密文和 16 字节认证标签。

| 偏移 | 长度 | 内容 |
| --- | --- | --- |
| 0 | 8 | ASCII 字符串 `L2FAVLT` 和版本字节 `0x01` |
| 8 | 16 | 随机盐 |
| 24 | 12 | GCM nonce |
| 36 | 可变 | 加密的记录数据及认证标签 |

明文以 32 位记录数开头。每条记录依次包含账号、密码、2FA 密钥或链接、邮箱链接和名称。每个字段由 32 位字节长度与 UTF-8 字节组成。账号库上限是 10,000 条记录和 16 MiB。

## 许可与参考

项目代码采用 [MIT 许可](LICENSE)。第三方依赖保留各自的许可。Java 可执行文件中附有 FlatLaf 和 Launch4j 启动器的许可文本。

- [RFC 6238 的 TOTP 测试向量](https://www.rfc-editor.org/rfc/rfc6238.html#appendix-B)
- [OWASP 关于 PBKDF2 的建议](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html#pbkdf2)
- [OWASP 加密存储指南](https://cheatsheetseries.owasp.org/cheatsheets/Cryptographic_Storage_Cheat_Sheet.html)
- [FlatLaf](https://www.formdev.com/flatlaf/) 和 [Launch4j](https://launch4j.sourceforge.net/)
