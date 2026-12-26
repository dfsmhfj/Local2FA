use crate::vault::{Entry, Vault};
#[test]
#[ignore = "Use the cross-language test script to prepare a new test folder."]
fn java_roundtrip() {
    let folder =
        std::path::PathBuf::from(std::env::var_os("LOCAL2FA_FIXTURES").expect("test directory"));
    let file = folder.join("from-java.2fav");
    let mut v = Vault::open(&file, "Interop-示例-only-123").unwrap();
    assert!(v.rows.len() == 1);
    assert!(
        v.rows[0].0
            == [
                "alice@example.invalid",
                " test value! ",
                "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
                "https://example.invalid/code?x=1",
                "样例甲"
            ]
    );
    let mut rows = v.rows.clone();
    rows.push(Entry(
        [
            "bob@example.invalid",
            "test!",
            "JBSWY3DPEHPK3PXP",
            "",
            "样例乙",
        ]
        .map(String::from),
    ));
    v.commit(&file, rows).unwrap();
    v.export(&folder.join("from-rust.2fav")).unwrap();
}
