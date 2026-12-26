import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.swing.*;
import javax.imageio.ImageIO;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;

public class GuiTest {
    static App app;
    static Path db;
    static Clipboard clipboard = new Clipboard("test-only");
    static String m="Demonstration-Only!中文", m2="New-password.例子2026";
    static String seed="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    static <T> T ui(Callable<T> fn) throws Exception {
        FutureTask<T> t=new FutureTask<>(fn);
        SwingUtilities.invokeAndWait(t); return t.get();
    }
    static Component find(Component c,Predicate<Component> test) {
        if(test.test(c)) return c;
        if(c instanceof Container p) for(Component child:p.getComponents()) {
            Component found=find(child,test);
            if(found!=null)return found;
        }
        return null;
    }
    static JButton button(String s) {
        return (JButton)find(app,c->c instanceof JButton b && (s.equals(b.getText()) || s.equals(b.getName())));
    }
    static JTextField input(String s){
        return (JTextField)find(app,c->c instanceof JTextField f && s.equals(f.getName()));
    }
    static void waitFor(String s) throws Exception {
        for(int i=0;i<125;i++){
            if(ui(()->{JButton b=button(s);return b!=null&&b.isEnabled();}))return;
            Thread.sleep(40);
        }
        shot("failed");throw new AssertionError("Button timeout: "+s);
    }
    static void click(String s)throws Exception {
        waitFor(s);ui(()->{button(s).doClick(0);return null;});
    }
    static void text(String s,String val)throws Exception {
        ui(()->{input(s).setText(val);return null;});
    }
    static void layout(Container root) {
        root.doLayout();
        for(Component c:root.getComponents())if(c instanceof Container child)layout(child);
    }
    static void shot(String name)throws Exception {
        ui(()->{
            app.tick();app.setSize(600,712);
            layout(app);layout(app);
            BufferedImage img=new BufferedImage(600,712,BufferedImage.TYPE_INT_RGB);
            Graphics2D g=img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            app.printAll(g);
            g.dispose();ImageIO.write(img,"png",new java.io.File("test/"+name+".png"));return null;
        });
    }
    static void check(boolean v){if(!v)throw new AssertionError();}
    static String clip()throws Exception{return (String)clipboard.getData(DataFlavor.stringFlavor);}
    public static void main(String[] args)throws Exception {
        try {run();System.exit(0);} catch(Throwable e){e.printStackTrace();System.exit(1);}
    }
    static void run()throws Exception {
        Path folder=Files.createTempDirectory(Path.of("test"),"isolated-");
        db=folder.resolve("vault.2fav");
        ui(()->{Ui.setup();app=new App(db,clipboard);return null;});
        shot("create");
        click("临时计算");click("填入示例");shot("temp");
        click("复制验证码");check(clip().matches("[0-9]{6}"));
        check(!Files.exists(db));
        click("账号管理");text("master",m);text("again",m);click("创建账号库");waitFor("＋ 添加账号");
        shot("empty");click("＋ 添加账号");
        text("name","工作邮箱");text("account","user@example.test");text("password","S3cr3t!示例");text("secret",seed);
        text("link","https://example.invalid/mail?dummy=only");
        shot("edit");click("保存账号");waitFor("复制密码");
        click("复制邮箱链接");check(clip().equals("https://example.invalid/mail?dummy=only"));
        check(ui(()->button("otp-0").getText().equals("复制验证码")));
        click("查看");check(ui(()->button("otp-0").getText().matches("[0-9]{3} [0-9]{3}")));click("隐藏");
        click("复制账号");check(clip().equals("user@example.test"));
        click("复制密码");check(clip().equals("S3cr3t!示例"));
        click("otp-0");check(clip().equals(new Totp(seed).code(System.currentTimeMillis())));
        click("＋ 添加账号");text("account","SecondUser");text("name","阅读笔记");
        text("secret",Totp.DEMO);click("保存账号");waitFor("otp-1");shot("list");
        text("search","EXAMPLE");check(ui(()->button("otp-0")==null));
        click("查看 / 编辑");text("account","changed.example@test.local");click("保存账号");
        waitFor("otp-1");click("立即锁定");shot("locked");
        check(ui(()->button("otp-1")==null));
        text("master","BadUnlock001");click("解锁账号库");waitFor("解锁账号库");
        text("master",m);click("解锁账号库");waitFor("otp-1");
        text("search","changed");click("复制账号");check(clip().equals("changed.example@test.local"));
        click("修改主密码");text("old",m);text("new",m2);text("confirm",m2);click("确认修改");waitFor("otp-1");
        Path backup=folder.resolve("copy.2fav");
        Vault.open(db,m2.toCharArray()).export(backup);
        text("search","changed");click("查看 / 编辑");click("删除账号");click("确认删除");waitFor("＋ 添加账号");
        check(Vault.open(db,m2.toCharArray()).rows.size()==1);
        ui(()->{app.importScreen(backup,true);return null;});
        text("backupPass",m2);click("合并导入");waitFor("otp-1");
        check(Vault.open(db,m2.toCharArray()).rows.size()==2);
        ui(()->{
            var time=App.class.getDeclaredField("lastTime");time.setAccessible(true);time.setLong(app,0);app.tick();
            return null;
        });
        waitFor("解锁账号库");
        Path fresh=folder.resolve("restored.2fav");
        ui(()->{app.shutdown();app=new App(fresh,clipboard);app.importScreen(backup,false);return null;});
        text("backupPass",m2);click("恢复账号库");waitFor("otp-1");
        click("临时计算");click("账号管理");waitFor("解锁账号库");
        check(Vault.open(fresh,m2.toCharArray()).rows.size()==2);
        System.out.println("PASS GUI: isolated clipboard, temporary mode, create, add, copy all, search, edit, lock, wrong/correct unlock, password change, delete, encrypted merge/restore, timeout, mode change.");
    }
}
