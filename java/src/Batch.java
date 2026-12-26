import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** An in-memory preview. Messages contain only line numbers and fixed descriptions. */
final class Batch {
    final List<Vault.Entry> rows = new ArrayList<>();
    final List<String> skipped = new ArrayList<>();
    int duplicates;

    private Batch() {}

    static Batch parse(String text, List<Vault.Entry> existing) throws Vault.Problem {
        if (text.length() > 4*1024*1024) throw new Vault.Problem("文本过长，请分批粘贴。");
        Batch batch = new Batch();
        Set<String> seen = new HashSet<>();
        for (Vault.Entry e : existing) seen.add(e.account());
        int line = 0;
        Iterator<String> lines = text.lines().iterator();
        while (lines.hasNext()) {
            String raw = lines.next();
            if (++line == 1 && raw.startsWith("\uFEFF")) raw = raw.substring(1);
            if (raw.isBlank()) continue;
            if (batch.rows.size()+batch.skipped.size() == 10_000)
                throw new Vault.Problem("每次最多检查 10000 条记录，请分批粘贴。");
            String error = batch.addLine(raw.strip(), seen);
            if (error != null) batch.skipped.add("第 "+line+" 行    "+error);
        }
        if (batch.rows.isEmpty() && batch.skipped.isEmpty())
            throw new Vault.Problem("没有可检查的文本，请先复制账号记录。");
        if (existing.size()+batch.rows.size() > 10_000)
            throw new Vault.Problem("导入后将超过 10000 条，请减少记录后重试。");
        return batch;
    }

    private String addLine(String line, Set<String> seen) {
        // Limit the split so an arbitrary number of comment fields costs one substring.
        String[] part = line.split("----", 5);
        if (part.length < 4 || part[0].isBlank() || part[1].isBlank()
                || part[2].isBlank() || part[3].isBlank())
            return "缺少字段，请检查四项内容和分隔符";
        String link = part[3].strip().split("(?U)\\s",2)[0].replace("\\:",":");
        if (!link.matches("(?i)https?://[^/?#\\s]\\S*")) return "邮箱链接格式不正确";
        try {
            Vault.Entry entry = new Vault.Entry("", part[0], part[1], part[2], link);
            if (!seen.add(entry.account())) {
                duplicates++;
                return "账号重复，保留原记录";
            }
            rows.add(entry);
            return null;
        } catch (IllegalArgumentException e) {
            return "请检查 2FA 密钥、链接或字段长度";
        }
    }

    String summary() {
        return "可导入 "+rows.size()+" 条     ·     重复 "+duplicates+" 条     ·     格式错误 "+(skipped.size()-duplicates)+" 条";
    }
}
