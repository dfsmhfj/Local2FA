use crate::vault::{Entry, Res};
use std::collections::HashSet;

pub const MAX_UNITS: usize = 4 * 1024 * 1024;
pub const TOO_LONG: &str = "文本过长，请分批粘贴。";

#[derive(Default)]
pub struct Batch {
    pub rows: Vec<Entry>,
    pub skipped: Vec<String>,
    pub duplicates: usize,
}

fn parse_line(line: &str) -> Res<Entry> {
    let mut fields = line.splitn(5, "----");
    let account = fields.next().unwrap_or_default().trim();
    let password = fields.next().unwrap_or_default();
    let secret = fields.next().unwrap_or_default().trim();
    // A fifth field is a comment, never a name or a credential.
    let link = fields
        .next()
        .unwrap_or_default()
        .split_whitespace()
        .next()
        .unwrap_or_default();
    if account.is_empty() || password.trim().is_empty() || secret.is_empty() || link.is_empty() {
        return Err("缺少字段，请检查四项内容和分隔符");
    }
    let row = Entry([
        account.to_owned(),
        password.to_owned(),
        secret.to_owned(),
        link.replace("\\:", ":"),
        String::new(),
    ]);
    let url = &row.0[3];
    if !url.split_once("://").is_some_and(|(scheme, rest)| {
        (scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http"))
            && !rest
                .split(['/', '?', '#'])
                .next()
                .unwrap_or_default()
                .is_empty()
    }) {
        return Err("邮箱链接格式不正确");
    }
    row.validate()
        .map_err(|_| "请检查 2FA 密钥、链接或字段长度")?;
    Ok(row)
}

impl Batch {
    pub fn parse(text: &str, existing: &[Entry]) -> Res<Self> {
        if text.encode_utf16().count() > MAX_UNITS {
            return Err(TOO_LONG);
        }
        let mut seen: HashSet<String> = existing.iter().map(|e| e.0[0].clone()).collect();
        let mut result = Self::default();
        // Preserve physical line numbers even for blank lines and old-style CRs.
        let mut lines = text
            .trim_start_matches('\u{feff}')
            .split_inclusive(['\r', '\n']);
        let mut cr = false;
        let mut number = 0;
        for raw in &mut lines {
            let continuation = cr && raw == "\n";
            cr = raw.ends_with('\r');
            if continuation {
                continue;
            }
            number += 1;
            let line = raw.trim();
            if line.is_empty() {
                continue;
            }
            if result.rows.len() + result.skipped.len() == 10_000 {
                return Err("每次最多检查 10000 条记录，请分批粘贴。");
            }
            let reason = match parse_line(line) {
                Ok(row) if seen.insert(row.0[0].clone()) => {
                    result.rows.push(row);
                    continue;
                }
                Ok(_) => {
                    result.duplicates += 1;
                    "账号重复，保留原记录"
                }
                Err(problem) => problem,
            };
            result.skipped.push(format!("第 {number} 行    {reason}"));
        }
        if result.rows.is_empty() && result.skipped.is_empty() {
            return Err("没有可检查的文本，请先复制账号记录。");
        }
        if existing.len() + result.rows.len() > 10_000 {
            return Err("导入后将超过 10000 条，请减少记录后重试。");
        }
        Ok(result)
    }

    pub fn summary(&self) -> String {
        format!(
            "可导入 {} 条     ·     重复 {} 条     ·     格式错误 {} 条",
            self.rows.len(),
            self.duplicates,
            self.skipped.len() - self.duplicates
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preview_respects_order_skips_comments_and_does_not_echo_secrets() {
        let first = "alice---- test pass ----JBSWY3DPEHPK3PXP----https\\://example.invalid/m?x=a:b&y=2----说明----其他";
        let second = "bob----demo!----otpauth://totp/test?secret=JBSWY3DPEHPK3PXP----http://example.invalid/ 说明";
        let sample=format!("\u{feff}{first}\r\n\r\n{first}\nbad----private-marker----123!----http://example.invalid/\r{second}\nwrong");
        let preview = Batch::parse(&sample, &[]).unwrap();
        assert_eq!(preview.rows.len(), 2);
        assert_eq!(preview.duplicates, 1);
        assert_eq!(preview.skipped.len(), 3);
        for (i, n) in [3, 4, 6].iter().enumerate() {
            assert!(preview.skipped[i].starts_with(&format!("第 {n} 行 ")));
        }
        assert!(!preview.skipped.join("").contains("private-marker"));
        let a = &preview.rows[0].0;
        assert!(
            a[0] == "alice"
                && a[1] == " test pass "
                && a[2] == "JBSWY3DPEHPK3PXP"
                && a[3] == "https://example.invalid/m?x=a:b&y=2"
                && a[4].is_empty()
        );
        assert!(preview.rows[1].0[3] == "http://example.invalid/");
        let again = Batch::parse(&first.replace("test pass", "different"), &preview.rows).unwrap();
        assert!(again.rows.is_empty() && again.duplicates == 1);
        assert!(Batch::parse("\n  \r\n", &[]).is_err());
        for bad in [
            "a----p----AA----https:///",
            "a----p--------https://example.invalid",
            "a----p----AA----file:///test",
            "a----p----AA",
            "----p----AA----http://example.invalid",
        ] {
            assert!(Batch::parse(bad, &[]).unwrap().rows.is_empty());
        }
        assert!(Batch::parse(&"x\n".repeat(10_001), &[]).is_err());
    }
}
