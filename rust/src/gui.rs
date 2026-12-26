use crate::batch::{Batch, MAX_UNITS, TOO_LONG};
use crate::vault::{totp, Entry, Res, Vault};
use std::{
    cell::RefCell,
    mem,
    path::PathBuf,
    ptr::{null, null_mut},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::*,
        Graphics::Gdi::*,
        System::{DataExchange::*, LibraryLoader::*, Memory::*},
        UI::{
            Controls::{Dialogs::*, *},
            Input::KeyboardAndMouse::*,
            WindowsAndMessaging::*,
        },
    },
};
use zeroize::Zeroizing;

const BG: u32 = 0xf5f8f6;
const GREEN: u32 = 0x5f7800;
const INK: u32 = 0x303314;
const GRAY: u32 = 0x686e53;
const RED: u32 = 0x3b41bc;
const WIDTH: i32 = 554;
const HEIGHT: i32 = 636;
const MAIN: u16 = 10;
const TEMP: u16 = 11;
const LOCK: u16 = 12;
const ADD: u16 = 13;
const EDIT: u16 = 14;
const CONFIRM: u16 = 15;
const REMOVE: u16 = 16;
const BACK: u16 = 17;
const SAVE: u16 = 18;
const LOGIN: u16 = 19;
const BACKUP: u16 = 20;
const IMPORT: u16 = 21;
const CHANGE: u16 = 22;
const RECOVER: u16 = 23;
const RESET: u16 = 24;
const DEMO: u16 = 25;
const SHOW: u16 = 26;
const COPY_CODE: u16 = 27;
const HELP: u16 = 28;
const COPY_USER: u16 = 29;
const COPY_PASS: u16 = 30;
const COPY_LINK: u16 = 31;
const COPY_SECRET: u16 = 32;
const BATCH: u16 = 33;
const PASTE_BATCH: u16 = 34;
const SAVE_BATCH: u16 = 35;
const QUERY: u16 = 40;
const LIST: u16 = 41;
const TIME: u16 = 42;
const CODE: u16 = 43;
const INFO: u16 = 44;
const MSG: u16 = 45;
const FIRST: u16 = 60;
const EYES: u16 = 80;
const TICK: u32 = WM_APP + 2;
thread_local! {static APP:RefCell<Option<App>>=const{ RefCell::new(None) };}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}
fn now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}
unsafe fn text(w: HWND) -> String {
    let mut b = Zeroizing::new(vec![0; GetWindowTextLengthW(w) as usize + 1]);
    let n = GetWindowTextW(w, b.as_mut_ptr(), b.len() as i32);
    String::from_utf16_lossy(&b[..n as usize])
}
unsafe fn set(w: HWND, s: &str) {
    if !w.is_null() {
        let buf = Zeroizing::new(wide(s));
        SetWindowTextW(w, buf.as_ptr());
    }
}
unsafe fn copy(owner: HWND, s: &str) -> Res<()> {
    if s.is_empty() {
        return Err("该项尚未填写。");
    }
    let chars = Zeroizing::new(wide(s));
    let handle = GlobalAlloc(GMEM_MOVEABLE, chars.len() * 2);
    let err = "复制失败，剪贴板可能正在使用中。";
    if handle.is_null() {
        return Err(err);
    }
    let dest = GlobalLock(handle) as *mut u16;
    if dest.is_null() {
        GlobalFree(handle);
        return Err(err);
    }
    std::ptr::copy_nonoverlapping(chars.as_ptr(), dest, chars.len());
    GlobalUnlock(handle);
    if OpenClipboard(owner) == 0 {
        GlobalFree(handle);
        return Err(err);
    }
    let ok = EmptyClipboard() != 0 && !SetClipboardData(13, handle).is_null();
    CloseClipboard();
    if !ok {
        GlobalFree(handle);
        return Err(err);
    }
    Ok(())
}
// Read CF_UNICODETEXT only on an explicit paste. The clipboard belongs to Windows.
unsafe fn read_paste(owner: HWND) -> Res<Zeroizing<String>> {
    let err = "剪贴板中没有可用的文本，请复制后重试。";
    if OpenClipboard(owner) == 0 {
        return Err("剪贴板正在使用中，请重试。");
    }
    let handle = GetClipboardData(13);
    let data = if handle.is_null() {
        null()
    } else {
        GlobalLock(handle) as *const u16
    };
    let result = if data.is_null() {
        Err(err)
    } else {
        let size = (GlobalSize(handle) / 2).min(MAX_UNITS + 1);
        let raw = std::slice::from_raw_parts(data, size);
        let parsed = match raw.iter().position(|&u| u == 0) {
            Some(n) => String::from_utf16(&raw[..n])
                .map(Zeroizing::new)
                .map_err(|_| err),
            None if size > MAX_UNITS => Err(TOO_LONG),
            None => Err(err),
        };
        GlobalUnlock(handle);
        parsed
    };
    CloseClipboard();
    result
}
unsafe fn picker(owner: HWND, save: bool) -> Option<PathBuf> {
    use std::os::windows::ffi::OsStringExt;
    let mut path = [0u16; 2048];
    if save {
        let file = wide(&format!("Local2FA-{}.2fav", now()));
        path[..file.len()].copy_from_slice(&file);
    }
    let mut dialog = OPENFILENAMEW::default();
    dialog.lStructSize = mem::size_of::<OPENFILENAMEW>() as u32;
    dialog.hwndOwner = owner;
    dialog.lpstrFilter = w!("加密备份 (*.2fav)\0*.2fav\0\0");
    dialog.lpstrDefExt = w!("2fav");
    dialog.lpstrFile = path.as_mut_ptr();
    dialog.nMaxFile = path.len() as u32;
    dialog.Flags = OFN_EXPLORER | OFN_NOCHANGEDIR | OFN_PATHMUSTEXIST | OFN_DONTADDTORECENT;
    let r = if save {
        GetSaveFileNameW(&mut dialog)
    } else {
        dialog.Flags |= OFN_FILEMUSTEXIST;
        GetOpenFileNameW(&mut dialog)
    };
    if r == 0 {
        return None;
    }
    let end = path.iter().position(|v| *v == 0)?;
    Some(std::ffi::OsString::from_wide(&path[..end]).into())
}
#[derive(Clone, Copy, PartialEq)]
enum Page {
    Create,
    Unlock,
    Home,
    Edit(Option<usize>),
    Delete(usize),
    Import,
    Batch,
    Change,
    Temp,
}
struct App {
    w: HWND,
    db: PathBuf,
    page: Page,
    vault: Option<Vault>,
    pending: Option<Batch>,
    backup: Option<PathBuf>,
    matches: Vec<usize>,
    fonts: [HFONT; 5],
    kids: Vec<HWND>,
    last: Instant,
    last_wall: u64,
    revealed: Option<(u16, Instant, u64)>,
    shown_second: u64,
}
impl App {
    unsafe fn new(w: HWND, db: PathBuf) -> Self {
        let fonts =
            [(15, 400), (15, 650), (22, 700), (36, 700), (13, 400)].map(|(size, weight)| {
                CreateFontW(
                    -size,
                    0,
                    0,
                    0,
                    weight,
                    0,
                    0,
                    0,
                    1,
                    0,
                    0,
                    5,
                    0,
                    if size == 36 {
                        w!("Consolas")
                    } else {
                        w!("Microsoft YaHei UI")
                    },
                )
            });
        let page = if db.exists() {
            Page::Unlock
        } else {
            Page::Create
        };
        Self {
            w,
            db,
            page,
            vault: None,
            pending: None,
            backup: None,
            matches: vec![],
            fonts,
            kids: vec![],
            last: Instant::now(),
            last_wall: now(),
            revealed: None,
            shown_second: 0,
        }
    }
    unsafe fn at(&self, id: u16) -> HWND {
        GetDlgItem(self.w, id.into())
    }
    unsafe fn get(&self, id: u16) -> Zeroizing<String> {
        Zeroizing::new(text(self.at(id)))
    }
    unsafe fn msg(&self, s: &str) {
        set(self.at(MSG), s);
    }
    unsafe fn control(
        &mut self,
        class: *const u16,
        id: u16,
        s: &str,
        style: u32,
        rect: [i32; 4],
        font: usize,
    ) -> HWND {
        let [x, y, w, h] = rect;
        let buf = Zeroizing::new(wide(s));
        let c = CreateWindowExW(
            0,
            class,
            buf.as_ptr(),
            WS_CHILD | WS_VISIBLE | style,
            x,
            y,
            w,
            h,
            self.w,
            id as usize as HMENU,
            GetModuleHandleW(null()),
            null(),
        );
        SendMessageW(c, WM_SETFONT, self.fonts[font] as usize, 1);
        self.kids.push(c);
        c
    }
    unsafe fn label(&mut self, id: u16, s: &str, x: i32, y: i32, width: i32, font: usize) {
        let height = [24, 25, 34, 56, 24][font];
        let flags = if font == 3 { 1 } else { 0 };
        self.control(
            w!("STATIC"),
            id,
            s,
            0x80 | 0x4000 | flags,
            [x, y, width, height],
            font,
        );
    }
    unsafe fn btn(&mut self, id: u16, s: &str, x: i32, y: i32, width: i32, h: i32) {
        self.control(
            w!("BUTTON"),
            id,
            s,
            WS_TABSTOP | BS_OWNERDRAW as u32,
            [x, y, width, h],
            1,
        );
    }
    unsafe fn field(&mut self, id: u16, s: &str, y: i32, masked: bool, initial: &str) {
        let width = if masked { 424 } else { 500 };
        let flags = if masked { ES_PASSWORD } else { 0 };
        let c = self.control(
            w!("EDIT"),
            id,
            initial,
            WS_TABSTOP | WS_BORDER | (ES_AUTOHSCROLL | flags) as u32,
            [27, y, width, 34],
            0,
        );
        SendMessageW(c, EM_SETMARGINS, 3, 10 | (10 << 16));
        SendMessageW(c, EM_SETLIMITTEXT, 65536, 0);
        SendMessageW(c, EM_SETCUEBANNER, 1, wide(s).as_ptr() as isize);
        if masked {
            self.btn(EYES + id - FIRST, "查看", 459, y, 68, 34);
        }
    }
    unsafe fn hide(&mut self) {
        let Some((id, _, _)) = self.revealed.take() else {
            return;
        };
        if id == SHOW {
            set(self.at(CODE), "●●●  ●●●");
            set(self.at(SHOW), "查看验证码");
        } else {
            let edit = self.at(FIRST + id - EYES);
            SendMessageW(edit, EM_SETPASSWORDCHAR, 0x25cf, 0);
            InvalidateRect(edit, null(), 1);
            set(self.at(id), "查看");
        }
    }
    unsafe fn show(&mut self, id: u16) -> Res<()> {
        let same = self.revealed.is_some_and(|r| r.0 == id);
        self.hide();
        if same {
            return Ok(());
        }
        let t = now();
        if id == SHOW {
            let otp = &self.selected()?.0[2];
            if otp.is_empty() {
                return Err("该账号未设置 2FA。");
            }
            let value = totp(otp, t)?.0;
            set(self.at(CODE), &format!("{} {}", &value[..3], &value[3..]));
            set(self.at(SHOW), "隐藏验证码");
        } else {
            let edit = self.at(FIRST + id - EYES);
            if edit.is_null() {
                return Ok(());
            }
            SendMessageW(edit, EM_SETPASSWORDCHAR, 0, 0);
            InvalidateRect(edit, null(), 1);
            set(self.at(id), "隐藏");
        }
        self.revealed = Some((id, Instant::now(), t / 30));
        Ok(())
    }
    unsafe fn draw(&mut self, page: Page) {
        self.hide();
        self.pending = None;
        self.page = page;
        self.shown_second = 0;
        self.matches.clear();
        if matches!(page, Page::Create | Page::Unlock | Page::Temp) {
            self.vault = None;
        }
        let visible = IsWindowVisible(self.w) != 0;
        if visible {
            SendMessageW(self.w, WM_SETREDRAW, 0, 0);
        }
        for c in self.kids.drain(..) {
            DestroyWindow(c);
        }
        self.label(101, "2FA  账号管理器", 27, 19, 330, 2);
        if self.vault.is_some() {
            self.btn(LOCK, "立即锁定", 411, 15, 116, 35);
        } else {
            self.label(102, "本机离线", 455, 26, 72, 1);
        }
        self.btn(MAIN, "账号管理", 27, 65, 246, 39);
        self.btn(TEMP, "临时计算", 281, 65, 246, 39);
        self.label(MSG, "", 27, 596, 421, 4);
        self.btn(HELP, "使用说明", 450, 588, 77, 32);
        let mut focus = FIRST;
        match page {
            Page::Create | Page::Unlock => {
                let create = page == Page::Create;
                self.label(
                    100,
                    if create {
                        "创建本地账号库"
                    } else {
                        "解锁账号库"
                    },
                    27,
                    145,
                    490,
                    2,
                );
                self.label(
                    103,
                    "账号、密码、2FA 密钥和邮箱链接一起加密保存在本机。",
                    27,
                    188,
                    495,
                    0,
                );
                self.label(0, "主密码", 27, 238, 300, 1);
                self.field(
                    FIRST,
                    if create {
                        "至少 12 个字符，请使用独立的主密码"
                    } else {
                        "请输入主密码"
                    },
                    268,
                    true,
                    "",
                );
                if create {
                    self.label(0, "确认主密码", 27, 320, 300, 1);
                    self.field(FIRST + 1, "再次输入主密码", 350, true, "");
                    self.btn(LOGIN, "创建账号库", 27, 410, 500, 44);
                    self.label(
                        103,
                        "请牢记主密码，遗忘后无法找回。请定期导出加密备份。",
                        27,
                        474,
                        500,
                        4,
                    );
                    self.btn(IMPORT, "从加密备份恢复", 27, 519, 500, 38);
                } else {
                    self.btn(LOGIN, "解锁账号库", 27, 333, 500, 44);
                    self.label(
                        103,
                        "5 分钟无操作后自动锁定，按 Ctrl + L 可立即锁定。",
                        27,
                        397,
                        500,
                        0,
                    );
                }
                self.msg("本机账号库   ·   AES-256-GCM 加密");
            }
            Page::Home => {
                focus = QUERY;
                let search = self.control(
                    w!("EDIT"),
                    QUERY,
                    "",
                    WS_TABSTOP | WS_BORDER | ES_AUTOHSCROLL as u32,
                    [27, 127, 262, 36],
                    0,
                );
                SendMessageW(search, EM_SETMARGINS, 3, 10 | (10 << 16));
                SendMessageW(
                    search,
                    EM_SETCUEBANNER,
                    1,
                    w!("搜索名称或账号     Ctrl + F") as isize,
                );
                self.btn(BATCH, "批量导入", 298, 127, 104, 36);
                self.btn(ADD, "＋ 添加账号", 411, 127, 116, 36);
                self.label(INFO, "", 27, 181, 330, 1);
                self.label(TIME, "", 388, 181, 139, 4);
                let list = self.control(
                    w!("LISTBOX"),
                    LIST,
                    "",
                    WS_BORDER
                        | WS_VSCROLL
                        | WS_TABSTOP
                        | (LBS_NOTIFY | LBS_NOINTEGRALHEIGHT | LBS_HASSTRINGS) as u32,
                    [27, 211, 500, 141],
                    0,
                );
                SendMessageW(list, LB_SETITEMHEIGHT, 0, 27);
                self.label(CODE, "●●●  ●●●", 27, 369, 205, 3);
                self.btn(SHOW, "查看验证码", 248, 372, 126, 41);
                self.btn(COPY_CODE, "复制验证码", 383, 372, 144, 41);
                for (i, (id, label)) in [
                    (COPY_USER, "复制账号"),
                    (COPY_PASS, "复制密码"),
                    (COPY_LINK, "复制邮箱链接"),
                    (EDIT, "查看 / 编辑"),
                ]
                .iter()
                .enumerate()
                {
                    self.btn(*id, label, 27 + 127 * i as i32, 439, 119, 38);
                }
                self.btn(BACKUP, "导出加密备份", 27, 521, 164, 36);
                self.btn(IMPORT, "导入备份", 199, 521, 155, 36);
                self.btn(CHANGE, "修改主密码", 362, 521, 165, 36);
                self.filter();
                self.msg("5 分钟无操作自动锁定   ·   Ctrl + L 立即锁定");
            }
            Page::Batch => {
                focus = PASTE_BATCH;
                self.label(100, "批量导入", 27, 129, 500, 2);
                self.label(
                    103,
                    "每行一个账号。链接后用 ---- 或空格隔开的说明会自动忽略。",
                    27,
                    172,
                    500,
                    0,
                );
                self.label(
                    102,
                    "账号----密码----2FA----邮箱验证码获取链接",
                    27,
                    202,
                    500,
                    1,
                );
                self.btn(PASTE_BATCH, "粘贴并检查     Ctrl + V", 27, 245, 500, 43);
                self.label(
                    INFO,
                    "等待粘贴，预览中不会显示账号或敏感字段。",
                    27,
                    312,
                    500,
                    1,
                );
                self.control(
                    w!("LISTBOX"),
                    LIST,
                    "",
                    WS_BORDER
                        | WS_VSCROLL
                        | WS_TABSTOP
                        | (LBS_NOINTEGRALHEIGHT | LBS_HASSTRINGS) as u32,
                    [27, 346, 500, 122],
                    0,
                );
                self.batch_note("有问题的行和重复账号会在这里列出行号。");
                self.label(
                    0,
                    "同名账号保留原记录。再次粘贴会替换本次预览。",
                    27,
                    481,
                    500,
                    4,
                );
                self.btn(BACK, "取消", 27, 523, 195, 43);
                self.btn(SAVE_BATCH, "确认导入", 232, 523, 295, 43);
                EnableWindow(self.at(SAVE_BATCH), 0);
                self.msg("只在本机处理，确认后加密保存。请注意清理剪贴板。");
            }
            Page::Edit(idx) => {
                self.label(
                    100,
                    if idx.is_some() {
                        "编辑账号"
                    } else {
                        "添加账号"
                    },
                    27,
                    122,
                    296,
                    2,
                );
                self.btn(COPY_SECRET, "复制 2FA 密钥", 385, 122, 142, 32);
                let old = idx.and_then(|i| self.vault.as_ref()?.rows.get(i)).cloned();
                let labels = [
                    "账号",
                    "密码",
                    "2FA 密钥",
                    "邮箱验证码获取链接",
                    "平台或名称（选填）",
                ];
                let hints = [
                    "邮箱、用户名或手机号",
                    "登录密码",
                    "Base32 密钥或 otpauth:// 链接",
                    "仅加密保存，不会自动访问",
                    "例如，工作邮箱",
                ];
                for i in 0..5 {
                    let y = 166 + i as i32 * 70;
                    self.label(0, labels[i], 27, y, 470, 1);
                    self.field(
                        FIRST + i as u16,
                        hints[i],
                        y + 24,
                        (1..=3).contains(&i),
                        old.as_ref().map(|e| e.0[i].as_str()).unwrap_or(""),
                    );
                }
                if idx.is_some() {
                    self.btn(REMOVE, "删除账号", 27, 531, 140, 40);
                }
                self.btn(BACK, "取消", 179, 531, 136, 40);
                self.btn(SAVE, "保存账号", 327, 531, 200, 40);
                self.msg("敏感字段默认遮盖。点击查看后最多显示 8 秒。");
            }
            Page::Delete(i) => {
                focus = BACK;
                self.label(100, "确定删除这条记录吗？", 27, 173, 500, 2);
                let user = self
                    .vault
                    .as_ref()
                    .and_then(|v| v.rows.get(i))
                    .map(|r| r.0[0].clone())
                    .unwrap_or_default();
                self.label(0, &user, 27, 235, 500, 1);
                self.label(
                    103,
                    "密码、2FA 密钥和邮箱链接也会被删除。此操作无法撤销。",
                    27,
                    276,
                    500,
                    0,
                );
                self.btn(BACK, "取消", 27, 349, 244, 43);
                self.btn(CONFIRM, "确认删除", 283, 349, 244, 43);
            }
            Page::Import => {
                self.label(100, "导入加密备份", 27, 163, 500, 2);
                self.label(
                    103,
                    if self.vault.is_some() {
                        "保留现有账号，跳过完全相同的记录。"
                    } else {
                        "恢复后，请使用备份的主密码解锁。"
                    },
                    27,
                    214,
                    500,
                    0,
                );
                self.label(0, "备份主密码", 27, 266, 490, 1);
                self.field(FIRST, "导出时的主密码", 295, true, "");
                self.btn(BACK, "取消", 27, 366, 242, 43);
                self.btn(RECOVER, "确认导入", 281, 366, 246, 43);
            }
            Page::Change => {
                self.label(100, "修改主密码", 27, 155, 500, 2);
                self.label(
                    103,
                    "旧备份仍然使用原来的主密码。修改后请重新导出备份。",
                    27,
                    199,
                    500,
                    0,
                );
                for (i, label) in ["当前主密码", "新主密码（至少 12 个字符）", "确认新主密码"]
                    .iter()
                    .enumerate()
                {
                    self.label(0, label, 27, 242 + 77 * i as i32, 450, 1);
                    self.field(FIRST + i as u16, label, 269 + 77 * i as i32, true, "");
                }
                self.btn(BACK, "取消", 27, 485, 240, 44);
                self.btn(RESET, "确认修改", 279, 485, 248, 44);
            }
            Page::Temp => {
                self.label(100, "验证密钥", 27, 153, 320, 2);
                self.btn(DEMO, "填入示例", 416, 148, 111, 34);
                self.field(FIRST, "粘贴 Base32 密钥或 otpauth:// 链接", 201, true, "");
                self.label(INFO, "", 27, 255, 500, 4);
                self.label(103, "当前验证码", 27, 318, 210, 1);
                self.label(TIME, "", 387, 318, 140, 0);
                self.label(CODE, "--- ---", 27, 356, 500, 3);
                self.btn(COPY_CODE, "复制验证码", 27, 441, 500, 46);
                self.msg("临时计算不会保存密钥   ·   SHA-1、6 位、30 秒");
            }
        }
        if visible {
            SendMessageW(self.w, WM_SETREDRAW, 1, 0);
        }
        RedrawWindow(
            self.w,
            null(),
            null_mut(),
            RDW_INVALIDATE | RDW_ERASE | RDW_ALLCHILDREN,
        );
        SetFocus(self.at(focus));
        self.tick();
    }

    unsafe fn filter(&mut self) {
        self.hide();
        let list = self.at(LIST);
        SendMessageW(list, LB_RESETCONTENT, 0, 0);
        self.matches.clear();
        let query = self.get(QUERY).trim().to_lowercase();
        if let Some(v) = &self.vault {
            for (i, e) in v.rows.iter().enumerate() {
                let t = if e.0[4].is_empty() {
                    e.0[0].clone()
                } else {
                    format!("{}     ·     {}", e.0[4], e.0[0])
                };
                if !t.to_lowercase().contains(&query) {
                    continue;
                }
                let label = wide(&format!("  {t}"));
                if SendMessageW(list, LB_ADDSTRING, 0, label.as_ptr() as isize) >= 0 {
                    self.matches.push(i);
                }
            }
        }
        SendMessageW(list, LB_SETCURSEL, 0, 0);
        let n = self.matches.len();
        set(
            self.at(INFO),
            if n == 0 {
                if query.is_empty() {
                    "暂无记录，请添加账号或批量导入"
                } else {
                    "没有找到匹配的账号"
                }
            } else {
                ""
            },
        );
        if n > 0 {
            set(self.at(INFO), &format!("我的账号   ·   {n}"));
        }
        self.selection();
    }
    unsafe fn selection(&mut self) {
        self.hide();
        let selected = self.selected().ok();
        for (id, field) in [
            (COPY_USER, 0),
            (COPY_PASS, 1),
            (COPY_LINK, 3),
            (COPY_CODE, 2),
            (SHOW, 2),
            (EDIT, 0),
        ] {
            EnableWindow(
                self.at(id),
                selected.is_some_and(|e| !e.0[field].is_empty()) as i32,
            );
        }
        set(
            self.at(CODE),
            if selected.is_some_and(|e| !e.0[2].is_empty()) {
                "●●●  ●●●"
            } else {
                "—"
            },
        );
    }
    unsafe fn index(&self) -> Res<usize> {
        let ix = SendMessageW(self.at(LIST), LB_GETCURSEL, 0, 0) as usize;
        self.matches
            .get(ix)
            .copied()
            .ok_or("请先选中一条账号记录。")
    }
    unsafe fn selected(&self) -> Res<&Entry> {
        self.vault
            .as_ref()
            .and_then(|v| v.rows.get(self.index().ok()?))
            .ok_or("请先选中一条账号记录。")
    }
    unsafe fn tick(&mut self) {
        let t = now();
        if self.vault.is_some()
            && (self.last.elapsed() >= Duration::from_secs(300)
                || t.saturating_sub(self.last_wall) >= 300)
        {
            self.draw(Page::Unlock);
            self.msg("已因 5 分钟无操作自动锁定。");
            return;
        }
        if self.revealed.is_some_and(|(id, start, step)| {
            start.elapsed() >= Duration::from_secs(8) || (id == SHOW && step != t / 30)
        }) {
            self.hide();
        }
        if self.shown_second == t {
            return;
        }
        self.shown_second = t;
        if matches!(self.page, Page::Temp | Page::Home) {
            set(self.at(TIME), &format!("{} 秒后更新", 30 - t % 30));
        }
        if self.page == Page::Temp {
            let value = self.get(FIRST);
            let result = totp(&value, t);
            let (code, hint) = match result {
                Ok((code, warn)) => (
                    format!("{}  {}", &code[..3], &code[3..]),
                    if warn {
                        "链接参数不同，仍按 SHA-1、6 位、30 秒计算。"
                    } else {
                        "每 30 秒自动更新。"
                    },
                ),
                Err(msg) => (
                    "---  ---".to_string(),
                    if value.is_empty() {
                        "密钥不区分大小写，支持空格和连字符。"
                    } else {
                        msg
                    },
                ),
            };
            set(self.at(INFO), hint);
            set(self.at(CODE), &code);
            EnableWindow(self.at(COPY_CODE), (!code.starts_with('-')) as i32);
            set(
                self.at(DEMO),
                if value.is_empty() {
                    "填入示例"
                } else {
                    "清空"
                },
            );
        }
    }
    unsafe fn activity(&mut self) {
        self.tick();
        self.last = Instant::now();
        self.last_wall = now();
    }
    unsafe fn home(&mut self) {
        self.draw(if self.vault.is_some() {
            Page::Home
        } else if self.db.exists() {
            Page::Unlock
        } else {
            Page::Create
        });
    }
    unsafe fn batch_note(&self, note: &str) {
        SendMessageW(self.at(LIST), LB_ADDSTRING, 0, wide(note).as_ptr() as isize);
    }
    unsafe fn preview_batch(&mut self, input: Res<Zeroizing<String>>) -> Res<()> {
        self.pending = None;
        EnableWindow(self.at(SAVE_BATCH), 0);
        SendMessageW(self.at(LIST), LB_RESETCONTENT, 0, 0);
        set(self.at(INFO), "没有待导入的记录，请重新粘贴。");
        let batch = Batch::parse(&input?, &self.vault.as_ref().ok_or("请先解锁。")?.rows)?;
        set(self.at(INFO), &batch.summary());
        if batch.skipped.is_empty() {
            self.batch_note("格式检查通过，可以确认导入。");
        } else {
            SendMessageW(self.at(LIST), WM_SETREDRAW, 0, 0);
            for note in &batch.skipped {
                self.batch_note(note);
            }
            SendMessageW(self.at(LIST), WM_SETREDRAW, 1, 0);
            InvalidateRect(self.at(LIST), null(), 1);
        }
        if !batch.rows.is_empty() {
            self.pending = Some(batch);
            EnableWindow(self.at(SAVE_BATCH), 1);
            self.msg("只导入通过检查的记录。取消或锁定会清空预览。");
        } else {
            self.msg("没有可导入的记录，请检查上方的行号。");
        }
        Ok(())
    }
    unsafe fn command(&mut self, id: u16) -> Res<()> {
        let page = self.page;
        let locked = "请先解锁。";
        match id {
            MAIN => {
                if !matches!(page, Page::Home | Page::Create | Page::Unlock) {
                    self.home()
                }
            }
            LOCK => {
                if self.vault.is_some() {
                    self.draw(Page::Unlock);
                    self.msg("账号库已锁定。");
                }
            }
            TEMP => {
                if page != Page::Temp {
                    self.draw(Page::Temp)
                }
            }
            BACK => {
                if let Page::Delete(i) = page {
                    self.draw(Page::Edit(Some(i)))
                } else if page == Page::Temp {
                    set(self.at(FIRST), "");
                    self.shown_second = 0;
                    self.tick()
                } else {
                    self.home()
                }
            }
            LOGIN if matches!(page, Page::Create | Page::Unlock) => {
                let pass = self.get(FIRST);
                if pass.is_empty() {
                    return Err("请输入主密码。");
                }
                let opened = if page == Page::Create {
                    if *pass != *self.get(FIRST + 1) {
                        return Err("两次输入的主密码不一致。");
                    }
                    let mut v = Vault::create(&pass)?;
                    v.commit(&self.db, vec![])?;
                    v
                } else {
                    set(self.at(FIRST), "");
                    self.hide();
                    Vault::open(&self.db, &pass)?
                };
                self.vault = Some(opened);
                self.draw(Page::Home);
            }
            ADD if page == Page::Home => self.draw(Page::Edit(None)),
            BATCH if page == Page::Home => self.draw(Page::Batch),
            PASTE_BATCH if page == Page::Batch => self.preview_batch(read_paste(self.w))?,
            SAVE_BATCH if page == Page::Batch => {
                let pending = self.pending.as_ref().ok_or("请先粘贴并检查。")?;
                let count = pending.rows.len();
                let skipped = pending.skipped.len();
                let v = self.vault.as_mut().ok_or(locked)?;
                let next = pending.rows.iter().chain(&v.rows).cloned().collect();
                v.commit(&self.db, next)?;
                self.draw(Page::Home);
                self.msg(&format!("已加密导入 {count} 条，跳过 {skipped} 条。"));
            }
            EDIT if page == Page::Home => self.draw(Page::Edit(Some(self.index()?))),
            SAVE => {
                if let Page::Edit(idx) = page {
                    let mut fields: [String; 5] =
                        std::array::from_fn(|i| text(self.at(FIRST + i as u16)));
                    for i in [0, 2, 3, 4] {
                        fields[i] = fields[i].trim().to_string()
                    }
                    fields[3] = fields[3].replace("\\:", ":");
                    let entry = Entry(fields);
                    entry.validate()?;
                    let v = self.vault.as_mut().ok_or(locked)?;
                    let mut next = v.rows.clone();
                    if let Some(i) = idx {
                        next[i] = entry
                    } else {
                        next.insert(0, entry)
                    }
                    v.commit(&self.db, next)?;
                    self.draw(Page::Home);
                    if let Some(i) = idx {
                        SendMessageW(self.at(LIST), LB_SETCURSEL, i, 0);
                        self.selection();
                    }
                    self.msg("账号已加密保存。");
                }
            }
            REMOVE => {
                if let Page::Edit(Some(i)) = page {
                    self.draw(Page::Delete(i))
                }
            }
            CONFIRM => {
                if let Page::Delete(i) = page {
                    let v = self.vault.as_mut().ok_or(locked)?;
                    let mut next = v.rows.clone();
                    next.remove(i);
                    v.commit(&self.db, next)?;
                    self.draw(Page::Home);
                    self.msg("记录已删除。");
                }
            }
            EYES..=84 if self.at(id) != null_mut() => self.show(id)?,
            SHOW if page == Page::Home => self.show(id)?,
            DEMO if page == Page::Temp => {
                self.hide();
                set(
                    self.at(FIRST),
                    if self.get(FIRST).is_empty() {
                        "JBSWY3DPEHPK3PXP"
                    } else {
                        ""
                    },
                );
                self.shown_second = 0;
                self.tick();
            }
            COPY_CODE if page == Page::Home || page == Page::Temp => {
                let code = if page == Page::Temp {
                    totp(&self.get(FIRST), now())?.0
                } else {
                    totp(&self.selected()?.0[2], now())?.0
                };
                copy(self.w, &code)?;
                self.msg("验证码已复制。");
            }
            COPY_USER | COPY_PASS | COPY_LINK if page == Page::Home => {
                let (i, msg) = match id {
                    COPY_USER => (0, "账号已复制。"),
                    COPY_PASS => (1, "密码已复制。"),
                    _ => (3, "邮箱链接已复制。"),
                };
                copy(self.w, &self.selected()?.0[i])?;
                self.msg(msg);
            }
            COPY_SECRET if matches!(page, Page::Edit(_)) => {
                copy(self.w, &self.get(FIRST + 2))?;
                self.msg("2FA 密钥已复制。");
            }
            BACKUP if page == Page::Home => {
                self.hide();
                let dest = picker(self.w, true);
                self.tick();
                if let Some(path) = dest {
                    self.vault.as_ref().ok_or(locked)?.export(&path)?;
                    self.msg("已导出加密备份，请妥善保管。");
                }
            }
            IMPORT if matches!(page, Page::Create | Page::Home) => {
                self.hide();
                let source = picker(self.w, false);
                self.tick();
                if source.is_some() && self.page == page {
                    self.backup = source;
                    self.draw(Page::Import);
                }
            }
            RECOVER if page == Page::Import => {
                let pass = self.get(FIRST);
                set(self.at(FIRST), "");
                self.hide();
                let extra = Vault::open(self.backup.as_ref().ok_or("请选择加密备份。")?, &pass)?;
                let n = if let Some(v) = self.vault.as_mut() {
                    v.merge(&self.db, extra)?
                } else {
                    let n = extra.rows.len();
                    self.vault = Some(extra.restore(&self.db)?);
                    n
                };
                self.backup = None;
                self.draw(Page::Home);
                self.msg(&format!("已导入 {n} 条记录。"));
            }
            CHANGE if page == Page::Home => self.draw(Page::Change),
            RESET if page == Page::Change => {
                let old = self.get(FIRST);
                let new = self.get(FIRST + 1);
                if *new != *self.get(FIRST + 2) {
                    return Err("两次输入的新主密码不一致。");
                }
                self.hide();
                self.vault
                    .as_mut()
                    .ok_or(locked)?
                    .change(&self.db, &old, &new)?;
                self.draw(Page::Home);
                self.msg("主密码已更新，请重新导出加密备份。");
            }
            HELP => {
                self.hide();
                MessageBoxW(self.w,w!("首次使用请设置至少 12 个字符的独立主密码，忘记后无法找回。\n账号、密码、2FA 密钥和邮箱链接加密保存在本机，链接不会自动打开。\n\n批量导入时，每行粘贴 账号----密码----2FA----邮箱验证码获取链接。\n检查行号后确认导入。同名账号会跳过，链接后的说明会忽略。\n\n先选中账号，再点击按钮复制所需内容。敏感字段仅短暂显示。\n能解锁账号库的人也能取得密码和 2FA 密钥。锁定不会清空系统剪贴板。\n\n5 分钟无操作、切换到临时计算或按 Ctrl + L 会锁定并丢弃未保存的编辑。\n临时计算使用 6 位 TOTP、SHA-1、30 秒周期，取决于设备时间。\n\n定期导出加密备份，使用导出时的主密码导入。重复项会跳过。\n保存位置   %LOCALAPPDATA%\\Local2FA\\accounts.2fav"),w!("使用说明"),MB_OK|MB_ICONINFORMATION);
                self.tick();
            }
            _ => {}
        }
        Ok(())
    }
    unsafe fn invoke(&mut self, id: u16) {
        let before = self.page;
        self.activity();
        if before != self.page {
            return;
        }
        if let Err(e) = self.command(id) {
            self.msg(e);
        }
    }
}

unsafe fn button_paint(item: &DRAWITEMSTRUCT) {
    let id = item.CtlID as u16;
    let primary = matches!(
        id,
        ADD | SAVE | LOGIN | COPY_CODE | RECOVER | RESET | SAVE_BATCH
    ) || (id == TEMP && !GetDlgItem(GetParent(item.hwndItem), DEMO.into()).is_null())
        || (id == MAIN && GetDlgItem(GetParent(item.hwndItem), DEMO.into()).is_null());
    let disabled = item.itemState & ODS_DISABLED != 0;
    let danger = matches!(id, REMOVE | CONFIRM);
    let h = item.hDC;
    let saved = SaveDC(h);
    let mut r = item.rcItem;
    let dc_brush = GetStockObject(DC_BRUSH);
    SetDCBrushColor(h, BG);
    FillRect(h, &r, dc_brush);
    let fill = if disabled {
        0xf0f0f0
    } else if item.itemState & ODS_SELECTED != 0 {
        0x475b00
    } else if danger {
        RED
    } else if primary {
        GREEN
    } else {
        0xe8f1ed
    };
    SetDCBrushColor(h, fill);
    SelectObject(h, dc_brush);
    SelectObject(h, GetStockObject(NULL_PEN));
    RoundRect(h, r.left, r.top, r.right, r.bottom, 12, 12);
    SetBkMode(h, TRANSPARENT as i32);
    SetTextColor(
        h,
        if disabled {
            0x898989
        } else if primary || danger || item.itemState & ODS_SELECTED != 0 {
            0xffffff
        } else {
            GREEN
        },
    );
    SelectObject(h, SendMessageW(item.hwndItem, WM_GETFONT, 0, 0) as _);
    let label = wide(&text(item.hwndItem));
    DrawTextW(
        h,
        label.as_ptr(),
        -1,
        &mut r,
        DT_SINGLELINE | DT_VCENTER | DT_CENTER | DT_NOPREFIX,
    );
    if item.itemState & ODS_FOCUS != 0 {
        InflateRect(&mut r, -5, -5);
        DrawFocusRect(h, &r);
    }
    RestoreDC(h, saved);
}
unsafe extern "system" fn proc(w: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_DRAWITEM if lp != 0 => {
            button_paint(&*(lp as *const DRAWITEMSTRUCT));
            return 1;
        }
        WM_CTLCOLORSTATIC => {
            let h = wp as HDC;
            let id = GetDlgCtrlID(lp as HWND) as u16;
            SetBkColor(h, BG);
            SetTextColor(
                h,
                match id {
                    CODE | TIME | 102 => GREEN,
                    103 | MSG => GRAY,
                    _ => INK,
                },
            );
            SetDCBrushColor(h, BG);
            return GetStockObject(DC_BRUSH) as isize;
        }
        WM_DESTROY => {
            KillTimer(w, 1);
            PostQuitMessage(0);
            return 0;
        }
        WM_COMMAND | WM_TIMER | TICK | WM_ACTIVATE => {
            APP.with(|cell| {
                let Ok(mut guard) = cell.try_borrow_mut() else {
                    return;
                };
                let Some(app) = guard.as_mut() else { return };
                if msg == WM_TIMER {
                    app.tick();
                    return;
                }
                if msg == WM_ACTIVATE {
                    app.tick();
                    if wp & 0xffff == 0 {
                        app.hide();
                    }
                    return;
                }
                if msg == TICK {
                    app.invoke(wp as u16);
                    return;
                }
                let id = wp as u16;
                if lp == 0 || app.at(id) != lp as HWND {
                    return;
                }
                let event = (wp >> 16) as u32;
                if event == EN_CHANGE {
                    if id == QUERY && app.page == Page::Home {
                        app.filter();
                    }
                    if id == FIRST && app.page == Page::Temp {
                        app.shown_second = 0;
                        app.tick();
                    }
                } else if id == LIST && event == LBN_SELCHANGE {
                    app.selection();
                } else if id == LIST && event == LBN_DBLCLK {
                    app.invoke(EDIT);
                } else if event == BN_CLICKED && !(FIRST..EYES).contains(&id) {
                    app.invoke(id);
                }
            });
            return 0;
        }
        _ => {}
    }
    DefWindowProcW(w, msg, wp, lp)
}
unsafe fn window() -> HWND {
    let name = w!("Local2FAWindow");
    let instance = GetModuleHandleW(null());
    let mut wc = WNDCLASSW::default();
    wc.lpszClassName = name;
    wc.hInstance = instance;
    wc.lpfnWndProc = Some(proc);
    wc.hbrBackground = CreateSolidBrush(BG);
    wc.hCursor = LoadCursorW(null_mut(), IDC_ARROW);
    wc.hIcon = LoadIconW(instance, 1usize as _);
    if wc.hIcon.is_null() {
        wc.hIcon = LoadIconW(null_mut(), IDI_APPLICATION);
    }
    RegisterClassW(&wc);
    let style = WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | WS_CLIPCHILDREN;
    let mut r = RECT {
        left: 0,
        top: 0,
        right: WIDTH,
        bottom: HEIGHT,
    };
    AdjustWindowRect(&mut r, style, 0);
    let (width, height) = (r.right - r.left, r.bottom - r.top);
    CreateWindowExW(
        0,
        name,
        w!("2FA 账号管理器  ·  Rust"),
        style,
        ((GetSystemMetrics(SM_CXSCREEN) - width) / 2).max(0),
        ((GetSystemMetrics(SM_CYSCREEN) - height) / 2).max(0),
        width,
        height,
        null_mut(),
        null_mut(),
        instance,
        null(),
    )
}
pub fn run() {
    unsafe {
        let Some(root) = std::env::var_os("LOCALAPPDATA") else {
            MessageBoxW(
                null_mut(),
                w!("找不到当前用户的本地应用数据目录。"),
                w!("Local2FA"),
                MB_ICONERROR,
            );
            return;
        };
        let w = window();
        if w.is_null() {
            return;
        }
        let mut app = App::new(
            w,
            PathBuf::from(root).join("Local2FA").join("accounts.2fav"),
        );
        app.draw(app.page);
        APP.with(|a| *a.borrow_mut() = Some(app));
        ShowWindow(w, SW_SHOW);
        SetFocus(GetDlgItem(w, FIRST.into()));
        UpdateWindow(w);
        SetTimer(w, 1, 200, None);
        let mut m = MSG::default();
        while GetMessageW(&mut m, null_mut(), 0, 0) > 0 {
            if matches!(
                m.message,
                WM_KEYDOWN | WM_LBUTTONDOWN | WM_MOUSEWHEEL | WM_RBUTTONDOWN
            ) {
                let handled = APP.with(|cell| {
                    let mut a = cell.borrow_mut();
                    let app = a.as_mut().unwrap();
                    let before = app.page;
                    app.activity();
                    if app.page != before {
                        return true;
                    }
                    if m.message != WM_KEYDOWN {
                        return false;
                    }
                    let ctrl = GetKeyState(VK_CONTROL as i32) < 0;
                    let key = m.wParam as u16;
                    let action = if ctrl && key == b'L' as u16 && app.vault.is_some() {
                        LOCK
                    } else if ctrl && key == b'V' as u16 && app.page == Page::Batch {
                        PASTE_BATCH
                    } else if ctrl && key == b'F' as u16 && app.page == Page::Home {
                        SetFocus(app.at(QUERY));
                        return true;
                    } else if key == VK_ESCAPE {
                        if app.page == Page::Home {
                            LOCK
                        } else {
                            BACK
                        }
                    } else if key == VK_RETURN {
                        let focus = GetDlgCtrlID(GetFocus()) as u16;
                        if (10..40).contains(&focus) || focus >= EYES {
                            focus
                        } else {
                            match app.page {
                                Page::Unlock | Page::Create => LOGIN,
                                Page::Temp => COPY_CODE,
                                Page::Edit(_) => SAVE,
                                Page::Home => EDIT,
                                Page::Change => RESET,
                                Page::Import => RECOVER,
                                Page::Batch => PASTE_BATCH,
                                Page::Delete(_) => BACK,
                            }
                        }
                    } else {
                        return false;
                    };
                    PostMessageW(w, TICK, action as usize, 0);
                    true
                });
                if handled {
                    continue;
                }
            }
            if m.message == WM_KEYDOWN && m.wParam == VK_TAB as usize {
                let next =
                    GetNextDlgTabItem(w, GetFocus(), (GetKeyState(VK_SHIFT as i32) < 0) as i32);
                if !next.is_null() {
                    SetFocus(next);
                }
                continue;
            }
            TranslateMessage(&m);
            DispatchMessageW(&m);
        }
        APP.with(|state| {
            if let Some(a) = state.borrow_mut().take() {
                for font in a.fonts {
                    DeleteObject(font);
                }
            }
        });
    }
}

#[cfg(test)]
#[test]
fn account_views() {
    let folder = std::env::temp_dir().join(format!("local2fa-ui-{}-{}", std::process::id(), now()));
    std::fs::create_dir(&folder).unwrap();
    let db = folder.join("app.2fav");
    unsafe {
        let w = window();
        assert!(!w.is_null());
        let mut app = App::new(w, db.clone());
        app.draw(Page::Create);
        for i in [FIRST, FIRST + 1] {
            set(app.at(i), "For Test Only 中文!!")
        }
        app.command(LOGIN).unwrap();
        assert!(app.page == Page::Home);
        app.command(ADD).unwrap();
        for (i, s) in [
            "demo",
            "test-password",
            "JBSWY3DPEHPK3PXP",
            "https://example.invalid/code",
            "示例",
        ]
        .iter()
        .enumerate()
        {
            set(app.at(FIRST + i as u16), s);
        }
        for i in 1..=3 {
            assert_ne!(SendMessageW(app.at(FIRST + i), EM_GETPASSWORDCHAR, 0, 0), 0)
        }
        app.command(SAVE).unwrap();
        assert_eq!(app.index().unwrap(), 0);
        assert_eq!(*app.get(CODE), "●●●  ●●●");
        app.command(SHOW).unwrap();
        assert_eq!(
            app.get(CODE).chars().filter(|c| c.is_ascii_digit()).count(),
            6
        );
        app.hide();
        assert_eq!(*app.get(CODE), "●●●  ●●●");
        set(app.at(QUERY), "nomatch");
        app.filter();
        assert!(app.index().is_err());
        set(app.at(QUERY), "demo");
        app.filter();
        app.command(EDIT).unwrap();
        assert_eq!(*app.get(FIRST + 3), "https://example.invalid/code");
        set(app.at(FIRST), "updated");
        app.command(SAVE).unwrap();
        assert_eq!(app.selected().unwrap().0[0], "updated");
        app.last_wall = 0;
        app.tick();
        assert!(app.vault.is_none() && app.page == Page::Unlock);
        set(app.at(FIRST), "For Test Only 中文!!");
        // An actual login button event records new activity after the forced timeout.
        app.invoke(LOGIN);
        assert!(app.page == Page::Home && app.matches.len() == 1);
        app.command(EDIT).unwrap();
        app.command(REMOVE).unwrap();
        app.command(CONFIRM).unwrap();
        assert!(app.page == Page::Home && app.vault.as_ref().unwrap().rows.is_empty());
        app.command(BATCH).unwrap();
        let sample = "name----sample----JBSWY3DPEHPK3PXP----https://example.invalid/m----说明\nbad";
        app.preview_batch(Ok(Zeroizing::new(sample.to_owned())))
            .unwrap();
        assert!(app.vault.as_ref().unwrap().rows.is_empty());
        assert!(app.get(INFO).contains("可导入 1 条"));
        assert!(app.preview_batch(Err("无文本")).is_err());
        assert!(app.command(SAVE_BATCH).is_err());
        app.preview_batch(Ok(Zeroizing::new(sample.to_owned())))
            .unwrap();
        app.command(BACK).unwrap();
        assert!(app.pending.is_none() && app.matches.is_empty());
        app.command(BATCH).unwrap();
        app.preview_batch(Ok(Zeroizing::new(sample.to_owned())))
            .unwrap();
        app.command(SAVE_BATCH).unwrap();
        assert!(
            app.pending.is_none() && app.selected().unwrap().0[3] == "https://example.invalid/m"
        );
        let saved = Vault::open(&db, "For Test Only 中文!!").unwrap();
        assert!(saved.rows.len() == 1 && saved.rows[0].0[1] == "sample");
        app.command(BATCH).unwrap();
        app.preview_batch(Ok(Zeroizing::new(sample.to_owned())))
            .unwrap();
        assert!(app.pending.is_none() && app.get(INFO).contains("重复 1 条"));
        app.preview_batch(Ok(Zeroizing::new(sample.replace("name", "new"))))
            .unwrap();
        app.command(TEMP).unwrap();
        assert!(app.pending.is_none());
        app.command(DEMO).unwrap();
        assert_eq!(
            app.get(CODE).chars().filter(|c| c.is_ascii_digit()).count(),
            6
        );
        app.command(MAIN).unwrap();
        assert!(app.vault.is_none() && app.page == Page::Unlock);
        DestroyWindow(w);
        for f in app.fonts {
            DeleteObject(f);
        }
    }
    std::fs::remove_file(db).unwrap();
    std::fs::remove_file(folder.join("vault.lock")).unwrap();
    std::fs::remove_dir(folder).unwrap();
}
