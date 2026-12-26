use aes_gcm::{
    aead::{AeadInPlace, KeyInit},
    Aes256Gcm, Nonce,
};
use hmac::{Hmac, Mac};
use sha1::Sha1;
use sha2::Sha256;
use std::{
    collections::HashSet,
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    path::Path,
};
use zeroize::{Zeroize, Zeroizing};

pub type Res<T> = Result<T, &'static str>;
const MAGIC: &[u8; 8] = b"L2FAVLT\x01";
const BAD: &str = "主密码不正确或文件损坏，未更改账号库。";
const IO: &str = "文件操作失败，请检查目录权限和可用空间。";
const LIMIT: usize = 16 * 1024 * 1024;
const LARGE: &str = "内容过长或账号库容量已满。";
const KEY_ERR: &str = "请检查 Base32 密钥，只能使用字母 A–Z 和数字 2–7。";

#[derive(Clone, PartialEq, Eq, Hash)]
pub struct Entry(pub [String; 5]);
impl Drop for Entry {
    fn drop(&mut self) {
        self.0.zeroize();
    }
}
impl Entry {
    pub fn validate(&self) -> Res<()> {
        let [account, password, otp, link, _] = &self.0;
        if account.trim().is_empty() {
            return Err("请输入账号。");
        }
        if account.contains("----") || self.0[4].contains("----") {
            return Err("请分栏填写，避免把密码或密钥显示在账号列表。");
        }
        if password.is_empty() && otp.is_empty() && link.is_empty() {
            return Err("请填写密码、2FA 密钥或邮箱链接中的至少一项。");
        }
        for (s, lim) in self.0.iter().zip([1024, 16384, 65536, 16384, 256]) {
            if s.encode_utf16().count() > lim || s.contains(['\0', '\n', '\r']) {
                return Err("输入内容过长或含有换行。");
            }
        }
        if !otp.is_empty() && totp(otp, 0)?.1 {
            return Err("账号库仅支持 SHA-1、6 位、30 秒的 TOTP。");
        }
        if !link.is_empty() {
            let l = link.to_ascii_lowercase();
            let host = l
                .strip_prefix("https://")
                .or_else(|| l.strip_prefix("http://"))
                .unwrap_or_default();
            if host.is_empty() || host.contains(char::is_whitespace) {
                return Err("请填写完整的 http 或 https 邮箱链接。");
            }
        }
        Ok(())
    }
}

fn url_decode(s: &str) -> Res<String> {
    let mut iter = s.bytes();
    let mut out = Vec::new();
    while let Some(c) = iter.next() {
        out.push(match c {
            b'+' => b' ',
            b'%' => {
                let mut digit = || {
                    iter.next()
                        .and_then(|b| (b as char).to_digit(16))
                        .ok_or(KEY_ERR)
                };
                (digit()? * 16 + digit()?) as u8
            }
            _ => c,
        })
    }
    String::from_utf8(out).map_err(|_| KEY_ERR)
}
pub fn totp(input: &str, seconds: u64) -> Res<(String, bool)> {
    let mut value = Zeroizing::new(input.trim().to_string());
    let mut warn = false;
    if value
        .get(..10)
        .is_some_and(|s| s.eq_ignore_ascii_case("otpauth://"))
    {
        let mut key = None;
        let (head, query) = value[10..]
            .split_once('?')
            .ok_or("链接缺少 secret 密钥。")?;
        warn = !head
            .split('/')
            .next()
            .unwrap_or_default()
            .eq_ignore_ascii_case("totp");
        for pair in query.split('#').next().unwrap_or_default().split('&') {
            let Some((name, val)) = pair.split_once('=') else {
                continue;
            };
            let val = url_decode(val)?;
            match url_decode(name)?.as_str() {
                "secret" if key.is_none() => key = Some(val),
                "algorithm" => {
                    warn |= !val.is_empty() && !val.replace('-', "").eq_ignore_ascii_case("sha1")
                }
                "digits" => warn |= !val.is_empty() && val != "6",
                "period" => warn |= !val.is_empty() && val != "30",
                _ => (),
            }
        }
        value = Zeroizing::new(key.ok_or("链接缺少 secret 密钥。")?);
    }
    let mut key = Zeroizing::new(Vec::new());
    let (mut acc, mut bits) = (0u16, 0);
    for c in value.chars().map(|c| c.to_ascii_uppercase()) {
        let n = match c {
            'A'..='Z' => c as u16 - 65,
            '2'..='7' => c as u16 - 50 + 26,
            '-' | '=' | '\u{feff}' => continue,
            w if w.is_whitespace() => continue,
            _ => return Err(KEY_ERR),
        };
        acc = (acc << 5) | n;
        bits += 5;
        if bits >= 8 {
            bits -= 8;
            key.push((acc >> bits) as u8);
            acc &= (1 << bits) - 1;
        }
    }
    if key.is_empty() {
        return Err("请填写完整的 Base32 密钥。");
    }
    let mut mac = <Hmac<Sha1> as Mac>::new_from_slice(&key).map_err(|_| KEY_ERR)?;
    mac.update(&(seconds / 30).to_be_bytes());
    let hash = mac.finalize().into_bytes();
    let offset = (hash[19] & 15) as usize;
    let n = u32::from_be_bytes(hash[offset..offset + 4].try_into().unwrap()) & 0x7fff_ffff;
    Ok((format!("{:06}", n % 1_000_000), warn))
}
fn rand<const N: usize>() -> Res<[u8; N]> {
    let mut b = [0u8; N];
    getrandom::getrandom(&mut b).map_err(|_| "无法生成安全随机数。")?;
    Ok(b)
}
fn derive(pass: &str, salt: &[u8]) -> Zeroizing<[u8; 32]> {
    let mut key = Zeroizing::new([0u8; 32]);
    pbkdf2::pbkdf2_hmac::<Sha256>(pass.as_bytes(), salt, 600_000, key.as_mut());
    key
}
fn read(path: &Path) -> Res<Vec<u8>> {
    let mut buf = Vec::new();
    File::open(path)
        .map_err(|_| IO)?
        .take(LIMIT as u64 + 1)
        .read_to_end(&mut buf)
        .map_err(|_| IO)?;
    if buf.len() > LIMIT || buf.len() < 52 || !buf.starts_with(MAGIC) {
        return Err("无法识别账号库或备份版本。");
    }
    Ok(buf)
}
fn take<'a>(data: &mut &'a [u8], n: usize) -> Res<&'a [u8]> {
    let (field, tail) = data.split_at_checked(n).ok_or(BAD)?;
    *data = tail;
    Ok(field)
}
fn number(data: &mut &[u8]) -> Res<usize> {
    Ok(u32::from_be_bytes(take(data, 4)?.try_into().unwrap()) as usize)
}
fn write_new(file: &Path, buf: &[u8]) -> Res<()> {
    let mut f = OpenOptions::new()
        .create_new(true)
        .write(true)
        .open(file)
        .map_err(|_| "无法写入，请检查权限或更换文件名。")?;
    f.write_all(buf).and_then(|_| f.sync_all()).map_err(|_| IO)
}
pub struct Vault {
    salt: [u8; 16],
    key: Zeroizing<[u8; 32]>,
    snapshot: Vec<u8>,
    pub rows: Vec<Entry>,
}
impl Vault {
    pub fn create(pass: &str) -> Res<Self> {
        if pass.chars().count() < 12 || pass.trim().is_empty() {
            return Err("请使用至少 12 个字符的独立主密码。");
        }
        let salt = rand()?;
        Ok(Self {
            key: derive(pass, &salt),
            salt,
            rows: vec![],
            snapshot: vec![],
        })
    }
    pub fn open(path: &Path, pass: &str) -> Res<Self> {
        let snapshot = read(path)?;
        let salt: [u8; 16] = snapshot[8..24].try_into().unwrap();
        let key = derive(pass, &salt);
        let mut plain = Zeroizing::new(snapshot[36..].to_vec());
        Aes256Gcm::new_from_slice(key.as_ref())
            .map_err(|_| BAD)?
            .decrypt_in_place(
                Nonce::from_slice(&snapshot[24..36]),
                &snapshot[..36],
                &mut *plain,
            )
            .map_err(|_| BAD)?;
        let mut data = plain.as_slice();
        let n = number(&mut data)?;
        if n > 10_000 {
            return Err(BAD);
        }
        let mut rows = Vec::with_capacity(n);
        for _ in 0..n {
            let mut row = Entry(Default::default());
            for field in &mut row.0 {
                let size = number(&mut data)?;
                if size > 262144 {
                    return Err(BAD);
                }
                *field = std::str::from_utf8(take(&mut data, size)?)
                    .map_err(|_| BAD)?
                    .to_string();
            }
            row.validate()?;
            rows.push(row);
        }
        if !data.is_empty() {
            return Err(BAD);
        }
        Ok(Self {
            key,
            salt,
            snapshot,
            rows,
        })
    }
    pub fn export(&self, file: &Path) -> Res<()> {
        write_new(file, &self.snapshot)
    }
    pub fn restore(mut self, file: &Path) -> Res<Self> {
        self.snapshot.clear();
        self.commit(file, self.rows.clone())?;
        Ok(self)
    }
    pub fn merge(&mut self, file: &Path, backup: Vault) -> Res<usize> {
        let mut rows = self.rows.clone();
        let mut seen: HashSet<_> = self.rows.iter().collect();
        for e in &backup.rows {
            if seen.insert(e) {
                rows.push(e.clone())
            }
        }
        let n = rows.len() - self.rows.len();
        if n > 0 {
            self.commit(file, rows)?;
        }
        Ok(n)
    }
    pub fn change(&mut self, file: &Path, old: &str, new: &str) -> Res<()> {
        // Verify against the authenticated file, without storing a password verifier.
        let prior = Self::open(file, old)?;
        if prior.snapshot != self.snapshot {
            return Err("文件已更新，请重新解锁。");
        }
        if old == new {
            return Err("请使用不同的新密码。");
        }
        let mut next = Self::create(new)?;
        next.snapshot = self.snapshot.clone();
        next.commit(file, self.rows.clone())?;
        *self = next;
        Ok(())
    }
    pub fn commit(&mut self, file: &Path, rows: Vec<Entry>) -> Res<()> {
        if rows.len() > 10000 {
            return Err(LARGE);
        }
        let mut data = Zeroizing::new(Vec::new());
        data.extend_from_slice(&(rows.len() as u32).to_be_bytes());
        for row in &rows {
            row.validate()?;
            for field in &row.0 {
                data.extend_from_slice(&(field.len() as u32).to_be_bytes());
                data.extend_from_slice(field.as_bytes());
            }
            if data.len() + 52 > LIMIT {
                return Err(LARGE);
            }
        }
        let iv = rand::<12>()?;
        let mut blob = MAGIC.to_vec();
        blob.extend_from_slice(&self.salt);
        blob.extend_from_slice(&iv);
        Aes256Gcm::new_from_slice(self.key.as_ref())
            .map_err(|_| BAD)?
            .encrypt_in_place(Nonce::from_slice(&iv), &blob, &mut *data)
            .map_err(|_| IO)?;
        blob.extend_from_slice(&data);
        let dir = file.parent().ok_or(IO)?;
        fs::create_dir_all(dir).map_err(|_| IO)?;
        let lock = OpenOptions::new()
            .write(true)
            .create(true)
            .truncate(false)
            .open(dir.join("vault.lock"))
            .map_err(|_| IO)?;
        lock.try_lock()
            .map_err(|_| "另一个窗口正在保存，请稍后重试。")?;
        let changed = if self.snapshot.is_empty() {
            file.try_exists().map_err(|_| IO)?
        } else {
            read(file)? != self.snapshot
        };
        if changed {
            return Err("账号库已更改，请重新解锁以免覆盖其他窗口的记录。");
        }
        let tmp = dir.join(format!("vault-{:016x}.tmp", u64::from_le_bytes(rand()?)));
        write_new(&tmp, &blob)?;
        if fs::rename(&tmp, file).is_err() {
            let _ = fs::remove_file(tmp);
            return Err(IO);
        }
        self.snapshot = blob;
        self.rows = rows;
        Ok(())
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rfc_6238() {
        let key = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        for (time, want) in [
            (59, "287082"),
            (1111111109, "081804"),
            (1111111111, "050471"),
            (1234567890, "005924"),
            (2000000000, "279037"),
            (20000000000, "353130"),
        ] {
            assert_eq!(totp(key, time).unwrap().0, want);
        }
        assert_eq!(
            totp("otpauth://totp/test?secret=JBSWY3DP%20ehpk-3pxp%3D%3D", 60).unwrap(),
            totp("JBSWY3DPEHPK3PXP", 60).unwrap()
        );
        assert!(totp("123", 60).is_err());
    }
    #[test]
    fn encrypted_store() {
        let dir = std::env::temp_dir().join(format!(
            "local2fa-test-{}",
            u64::from_le_bytes(rand().unwrap())
        ));
        let file = dir.join("test.2fav");
        let p = "Only a test password!临时";
        let mut v = Vault::create(p).unwrap();
        v.commit(
            &file,
            vec![Entry(
                [
                    "name",
                    "sample-password",
                    "JBSWY3DPEHPK3PXP",
                    "https://example.invalid",
                    "标签",
                ]
                .map(String::from),
            )],
        )
        .unwrap();
        assert!(Vault::open(&file, "wrong").is_err());
        let mut other = Vault::open(&file, p).unwrap();
        assert!(other.rows == v.rows);
        v.commit(&file, vec![]).unwrap();
        assert!(other.commit(&file, vec![]).is_err());
        let mut buf = read(&file).unwrap();
        buf[39] ^= 1;
        fs::write(&file, buf).unwrap();
        assert!(Vault::open(&file, p).is_err());
        for name in ["test.2fav", "vault.lock"] {
            fs::remove_file(dir.join(name)).unwrap();
        }
        fs::remove_dir(&dir).unwrap();
    }
}
