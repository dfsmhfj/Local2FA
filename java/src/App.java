import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;

final class App extends Ui {
    private final Path file;
    private final Clipboard clipboard;
    private final JPanel body=box(new BorderLayout());
    private final JButton accounts=action("账号管理",this::home);
    private final JButton calculator=action("临时计算",this::temporary);
    private final JButton lock=action("立即锁定",()->lock("账号库已锁定。"));
    private final JLabel status=caption("");
    private final JLabel badge=label("●  本地离线",12,true,GREEN);
    private final List<Runnable> clocks=new ArrayList<>();
    private final List<JTextField> inputs=new ArrayList<>();
    private long lastTime=System.currentTimeMillis(), lastNano=System.nanoTime();
    private String normalStatus;
    private long noticeUntil;
    private long generation;
    private boolean simple, busy;
    private Runnable cancel;
    private JTextField search;
    private String query="";
    private int page;
    private static final int PAGE=12;
    private static final long IDLE=300_000L;
    private Vault vault;
    private Batch pending;

    App(Path db, Clipboard clipboard) {
        file=db; this.clipboard=clipboard;
        setLayout(new BorderLayout(0,15)); setBackground(PAPER);
        setBorder(new EmptyBorder(21,26,14,26));
        setPreferredSize(new Dimension(600,712));
        Stack head=new Stack();
        JPanel brand=box(new BorderLayout(12,0));
        brand.add(new JLabel(new ImageIcon(logo(44))),BorderLayout.WEST);
        brand.add(label("2FA 账号管理器",23,true,INK));
        JPanel controls=box(new BorderLayout(8,0));
        controls.add(badge);controls.add(lock,BorderLayout.EAST);
        controls.setBorder(new EmptyBorder(5,0,5,0));
        brand.add(controls,BorderLayout.EAST);
        head.line(brand,46); head.space(15);
        Surface tabs=new Surface(new GridLayout(1,2,3,0),19,new Color(0xe3ede8),3,3);
        tabs.add(accounts);tabs.add(calculator);
        head.line(tabs,49);
        add(head,BorderLayout.NORTH);
        add(body);
        JButton help=action("使用说明",this::help);
        JPanel bottom=row(status,help);
        bottom.setPreferredSize(new Dimension(40,32));
        add(bottom,BorderLayout.SOUTH);
        key(this,"ctrl L",()->{if(vault!=null)lock("账号库已锁定。");});
        key(this,"ctrl F",()->{if(search!=null){search.requestFocusInWindow();search.selectAll();}});
        key(this,"ESCAPE",()->{if(!busy && cancel!=null) cancel.run();});
        home();
    }

    void active() {
        long now=System.currentTimeMillis();
        if (expired(now)) lock("已因 5 分钟无操作自动锁定。");
        lastTime=now;lastNano=System.nanoTime();
    }
    private boolean expired(long now) {
        return vault!=null && (now-lastTime>=IDLE || (System.nanoTime()-lastNano)/1_000_000>=IDLE);
    }
    void tick() {
        long now=System.currentTimeMillis();
        if (expired(now)) {lock("已因 5 分钟无操作自动锁定。");return;}
        if (noticeUntil!=0 && now>=noticeUntil) resetStatus();
        for (Runnable clock:clocks) clock.run();
    }
    void shutdown() {
        generation++;
        pending=null;
        vault=null; query=""; cancel=null; search=null;
        clocks.clear(); wipeFields(); body.removeAll();
    }
    private void wipeFields() {
        for (JTextField c:inputs) c.setText("");
        inputs.clear();
    }
    private <T extends JTextField> T track(T control) {
        inputs.add(control); return control;
    }
    private void notice(String text,boolean error) {
        noticeUntil=System.currentTimeMillis()+(error?10000:3600);
        status.setForeground(error?RED:GREEN);status.setText(text);status.setToolTipText(text);
    }
    private void resetStatus() {
        noticeUntil=0; status.setForeground(GRAY);status.setText(normalStatus);status.setToolTipText(normalStatus);
    }
    private void switchPage(boolean temp,String footer) {
        generation++;
        pending=null;
        cancel=null; search=null; clocks.clear(); wipeFields();
        body.removeAll(); simple=temp;
        accounts.setFont(f(15,!temp));calculator.setFont(f(15,temp));
        Color pale=new Color(0xe3ede8);
        style(accounts,temp?pale:WHITE,temp?GRAY:GREEN);
        style(calculator,temp?WHITE:pale,temp?GREEN:GRAY);
        lock.setVisible(vault!=null);badge.setVisible(vault==null);
        normalStatus=footer;resetStatus();
    }
    private void display(JComponent component,JComponent focus) {
        body.add(component);
        revalidate();repaint();
        if (focus!=null) SwingUtilities.invokeLater(()->focus.requestFocusInWindow());
        tick();
    }
    private void card(Stack s,JComponent focus) {
        Surface card=new Surface(new BorderLayout(),23,WHITE,19,24);
        card.add(s);
        display(card,focus);
    }
    private void lock(String reason) {
        generation++;busy=false;
        vault=null;query="";page=0;
        gate(); notice(reason,false);
    }
    private void home() {
        if (busy) return;
        if (vault==null) gate(); else listing();
    }
    private <T> void runTask(String progress, Callable<T> task, Consumer<T> success, char[]... erase) {
        if (busy) { for(char[] p:erase) Arrays.fill(p,'\0'); return; }
        busy=true;
        long job=generation;
        status.setText(progress);status.setForeground(GREEN);noticeUntil=0;
        List<JComponent> frozen=new ArrayList<>();
        freeze(body,frozen);
        new SwingWorker<T,Void>() {
            @Override protected T doInBackground() throws Exception {
                try {return task.call();}
                finally {for(char[] p:erase) Arrays.fill(p,'\0');}
            }
            @Override protected void done() {
                if (job!=generation) return;
                busy=false;
                for(JComponent c:frozen) c.setEnabled(true);
                try {
                    T result=get();
                    if(expired(System.currentTimeMillis())){lock("账号库已自动锁定。");return;}
                    lastTime=System.currentTimeMillis(); lastNano=System.nanoTime();
                    success.accept(result);
                } catch (Exception e) {
                    Throwable t=e.getCause()==null?e:e.getCause();
                    notice(t instanceof Vault.Problem?t.getMessage():
                        "操作未完成，请检查文件、目录权限或可用空间。",true);
                }
            }
        }.execute();
    }
    private static void freeze(Container root,List<JComponent> list) {
        for(Component c:root.getComponents()) {
            if (c instanceof JButton || c instanceof JTextField) {
                if (c.isEnabled()) {list.add((JComponent)c);c.setEnabled(false);}
            } else if (c instanceof Container p) freeze(p,list);
        }
    }
    private void copy(String text,String type) {
        if (text.isEmpty()) return;
        try {
            StringSelection sel=new StringSelection(text);
            clipboard.setContents(sel,sel);
            notice(type+"已复制到剪贴板。",false);
        } catch (IllegalStateException e) {notice("剪贴板正在使用中，请重试。",true);}
    }
    private void gate() {
        boolean fresh=Files.notExists(file);
        switchPage(false,"加密保存在此 Windows 用户的本地目录");
        Stack s=new Stack();
        s.add(Box.createVerticalGlue());
        s.line(title(fresh?"创建本地账号库":"解锁账号库"),33);
        s.space(5);
        s.line(caption(fresh?"账号、密码、2FA 密钥和邮箱链接会一起加密保存在本机。":
            "请输入主密码，查看账号、密码和实时验证码。"),24);
        s.space(22);
        JPasswordField master=track(password("master",fresh?"至少 12 个字符，请使用独立的主密码":"请输入主密码"));
        JPasswordField again=track(password("again","再次输入主密码"));
        s.field("主密码",master);
        if (fresh) s.field("确认主密码",again);
        Runnable submit=()->{
            if(busy)return;
            char[] m=master.getPassword(), a=again.getPassword();
            boolean match=Arrays.equals(m,a); Arrays.fill(a,'\0');
            if (m.length==0 || (fresh && !match)) {
                notice(m.length==0?"请输入主密码。":"两次输入的主密码不一致。",true);
                Arrays.fill(m,'\0'); return;
            }
            master.setText(""); again.setText("");
            runTask(fresh?"正在创建加密账号库…":"正在解锁…",
                ()->fresh?Vault.create(file,m):Vault.open(file,m),
                v->{vault=v;query="";page=0;listing();},m);
        };
        master.addActionListener(e->{if(fresh)again.requestFocusInWindow();else submit.run();});
        again.addActionListener(e->submit.run());
        s.space(4);
        s.line(primary(fresh?"创建账号库":"解锁账号库",submit),47);
        s.space(13);
        s.line(caption(fresh?"请牢记主密码，遗忘后无法找回。建议定期导出加密备份。":
            "5 分钟无操作自动锁定，也可以按 Ctrl + L 立即锁定。"),24);
        if(fresh) {
            s.space(19);s.line(new JSeparator(),2);s.space(12);
            s.line(row(caption("已有其他设备的加密备份？"),action("从备份恢复",()->chooseBackup(false))),36);
        }
        s.add(Box.createVerticalGlue());
        card(s,master);
    }
    private void temporary() {
        if(busy || simple) return;
        vault=null;query="";page=0;
        switchPage(true,"临时密钥不会保存到账号库");
        Stack s=new Stack();
        s.add(Box.createVerticalGlue());
        JPasswordField field=track(password("temp","粘贴 Base32 密钥或 otpauth:// 链接"));
        JButton demo=action("填入示例",()->{
            if(field.getDocument().getLength()==0) field.setText(Totp.DEMO);
            else field.setText("");
            field.requestFocusInWindow();
        });
        s.line(row(fieldLabel("验证密钥"),demo),34);s.space(7);
        s.line(field,50);s.space(6);
        JLabel note=caption("");
        s.line(note,25);s.space(21);
        Ticket ticket=new Ticket();
        s.line(ticket,181);s.space(17);
        Totp[] current={null};
        Runnable copyCode=()->{if(current[0]!=null)copy(current[0].code(System.currentTimeMillis()),"验证码");};
        JButton copyButton=primary("复制验证码",copyCode);
        s.line(copyButton,48);s.add(Box.createVerticalGlue());
        long[] last={-1};
        Runnable clock=()->{
            long now=System.currentTimeMillis();
            if (now/1000==last[0])return;
            last[0]=now/1000;
            ticket.code=current[0]==null?"":current[0].code(now);
            ticket.left=30-(int)(now/1000%30);
            ticket.repaint();
        };
        clocks.add(clock);
        Runnable update=()->{
            String raw=value(field);
            demo.setText(raw.isEmpty()?"填入示例":"清空");
            note.setForeground(GRAY);
            note.setText("不区分大小写，可用空格或连字符分隔。");
            current[0]=null;
            if (!raw.isBlank()) try {
                current[0]=new Totp(raw);
                if (current[0].mismatch) {
                    note.setText("链接参数不同，仍按 SHA-1、6 位、30 秒计算。"); note.setForeground(RED);
                } else if(raw.equals(Totp.DEMO)) note.setText("公开示例密钥，仅供试用。");
            } catch (IllegalArgumentException ex) {note.setForeground(RED);note.setText(ex.getMessage());}
            copyButton.setEnabled(current[0]!=null);
            last[0]=-1;clock.run();resetStatus();
        };
        changed(field,update);update.run();
        field.addActionListener(e->copyCode.run());
        cancel=()->field.setText("");
        card(s,field);
    }
    private void listing() {
        switchPage(false,"5 分钟无操作自动锁定   ·   Ctrl + L 立即锁定");
        Vault session=vault;
        JPanel area=box(new BorderLayout(0,10));
        Stack top=new Stack();
        JTextField filter=track(input("search","搜索名称或账号     Ctrl + F",false));
        search=filter;
        filter.setText(query);
        JButton add=primary("＋ 添加账号",()->editor(-1));
        JPanel actions=group(action("批量导入",this::batchScreen),add);
        actions.setPreferredSize(new Dimension(260,42));
        top.line(row(filter,actions),44);
        JLabel count=fieldLabel(""), remain=caption("");
        top.space(7);top.line(row(count,remain),25);
        area.add(top,BorderLayout.NORTH);
        JPanel container=box(new BorderLayout());
        JScrollPane scroll=new JScrollPane(container,ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);scroll.setOpaque(false);scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(32);
        area.add(scroll);
        Stack bottom=new Stack();
        JPanel pager=box(new BorderLayout(12,0));
        bottom.line(pager,32);bottom.space(7);
        bottom.line(group(action("导出加密备份",this::backup),action("导入备份",()->chooseBackup(true)),
            action("修改主密码",this::changeMaster)),36);
        area.add(bottom,BorderLayout.SOUTH);
        Runnable refresh=()->{
            if (filter!=search || session!=vault) return;
            query=filter.getText();
            String needle=query.strip().toLowerCase(java.util.Locale.ROOT);
            java.util.List<Integer> matches=new ArrayList<>();
            for (int i=0;i<session.rows.size();i++) {
                Vault.Entry r=session.rows.get(i);
                if ((r.name()+" "+r.account()).toLowerCase(java.util.Locale.ROOT).contains(needle)) matches.add(i);
            }
            int n=matches.size();
            count.setText(needle.isEmpty()?"我的账号  ·  "+n:"搜索结果  ·  "+n);
            page=Math.max(0,Math.min(page,Math.max(0,(n-1)/PAGE)));
            pager.removeAll();clocks.clear();container.removeAll();
            remain.setText("");
            if (n==0) {
                Surface empty=new Surface(new GridBagLayout(),20,WHITE,10,10);
                Stack text=new Stack();
                JLabel t=title(needle.isEmpty()?"还没有保存账号":"没有匹配的账号");
                t.setHorizontalAlignment(SwingConstants.CENTER);
                text.line(t,35);
                JLabel help=caption(needle.isEmpty()?"点击「添加账号」或「批量导入」，也可以导入加密备份。":"请尝试其他名称或账号。");
                help.setHorizontalAlignment(SwingConstants.CENTER);
                text.line(help,30); empty.add(text);
                container.add(empty);
            } else {
                Stack cards=new Stack();
                for(int k=page*PAGE;k<Math.min(n,(page+1)*PAGE);k++){
                    int index=matches.get(k);
                    cards.line(entryCard(session.rows.get(index),index),117);cards.space(8);
                }
                if(!clocks.isEmpty()) {
                    long[] last={-1};
                    clocks.add(()->{
                        long sec=System.currentTimeMillis()/1000;
                        if(sec==last[0])return;
                        last[0]=sec;
                        int left=30-(int)(sec%30);
                        remain.setText("验证码已遮盖   ·   "+left+" 秒后更新");
                        remain.setForeground(left<=5?new Color(0x9c5e11):GRAY);
                    });
                }
                container.add(cards,BorderLayout.NORTH);
            }
            if(n>PAGE) {
                JLabel mark=caption("第 "+(page+1)+" / "+((n+PAGE-1)/PAGE)+" 页");
                mark.setHorizontalAlignment(SwingConstants.CENTER);
                JButton prev=action("上一页",()->{page--;listing();});
                JButton next=action("下一页",()->{page++;listing();});
                prev.setEnabled(page>0); next.setEnabled((page+1)*PAGE<n);
                pager.add(prev,BorderLayout.WEST);pager.add(mark);pager.add(next,BorderLayout.EAST);
            } else {
                JLabel tip=caption("备份包含所有账号，使用导出时的主密码解锁。");
                tip.setHorizontalAlignment(SwingConstants.CENTER);
                pager.add(tip);
            }
            for (Runnable clock:clocks) clock.run();
            container.revalidate();container.repaint();
            pager.revalidate();pager.repaint();
            scroll.getVerticalScrollBar().setValue(0);
        };
        changed(filter,()->{if(search==filter){page=0;refresh.run();}});
        refresh.run();
        cancel=()->{if(!filter.getText().isEmpty())filter.setText("");else lock("账号库已锁定。");};
        display(area,filter);
    }
    private JComponent entryCard(Vault.Entry entry,int index) {
        Surface card=new Surface(new BorderLayout(0,9),20,WHITE,11,14);
        String name=entry.name().isEmpty()?entry.account():entry.name();
        Surface icon=new Surface(new GridBagLayout(),14,LIGHT,0,0);
        icon.setPreferredSize(new Dimension(45,45));
        icon.add(label(name.substring(0,name.offsetByCodePoints(0,1)).toUpperCase(java.util.Locale.ROOT),19,true,GREEN));
        Stack who=new Stack();
        who.line(label(name,16,true,INK),25);
        who.line(caption(entry.name().isEmpty()?(entry.password().isEmpty()?"仅保存 2FA":"已保存密码"):entry.account()),22);
        JPanel heading=box(new BorderLayout(11,0));
        heading.add(icon,BorderLayout.WEST);
        heading.add(who);
        if(!entry.secret().isEmpty()){
            Totp totp=new Totp(entry.secret());
            JButton code=action("复制验证码",()->copy(totp.code(System.currentTimeMillis()),"验证码"));
            code.setName("otp-"+index);
            code.setToolTipText("复制当前 6 位验证码");
            code.setFont(f(14,true));
            code.setPreferredSize(new Dimension(120,42));
            style(code,LIGHT,GREEN);
            long[] shownUntil={0};
            JButton show=action("查看",()->{});
            show.setPreferredSize(new Dimension(62,42));
            Runnable conceal=()->{
                shownUntil[0]=0;
                code.setText("复制验证码");code.setFont(f(14,true));show.setText("查看");
            };
            show.addActionListener(e->{
                if(shownUntil[0]!=0) {conceal.run();return;}
                long now=System.currentTimeMillis();
                shownUntil[0]=Math.min(now+8000,(now/Totp.PERIOD+1)*Totp.PERIOD);
                String token=totp.code(now);
                code.setFont(new Font("Consolas",Font.BOLD,21));
                code.setText(token.substring(0,3)+" "+token.substring(3));
                show.setText("隐藏");
            });
            clocks.add(()->{
                long now=System.currentTimeMillis();
                if(shownUntil[0]!=0 && (now>=shownUntil[0] || shownUntil[0]-now>8000))conceal.run();
            });
            heading.add(row(code,show),BorderLayout.EAST);
        }else heading.add(caption("未设置 2FA"),BorderLayout.EAST);
        card.add(heading);
        JButton pass=action(entry.password().isEmpty()?"未设置密码":"复制密码",()->copy(entry.password(),"密码"));
        pass.setEnabled(!entry.password().isEmpty());
        JButton link=action(entry.link().isEmpty()?"未设置链接":"复制邮箱链接",()->copy(entry.link(),"邮箱链接"));
        link.setEnabled(!entry.link().isEmpty());
        JPanel opts=group(action("复制账号",()->copy(entry.account(),"账号")),pass,link,
            action("查看 / 编辑",()->editor(index)));
        opts.setPreferredSize(new Dimension(300,34));
        card.add(opts,BorderLayout.SOUTH);
        return card;
    }
    private void batchScreen() {
        if (vault==null || busy) return;
        switchPage(false,"只在本机处理，确认后加密保存。请注意清理剪贴板。");
        long screen=generation;
        Stack s=new Stack();
        s.line(title("批量导入"),34);s.space(5);
        s.line(caption("每行一个账号。链接后用 ---- 或空格隔开的说明会自动忽略。"),25);
        s.line(label("账号----密码----2FA----邮箱验证码获取链接",15,true,GREEN),29);
        s.space(13);
        JLabel result=fieldLabel("等待粘贴，预览中不会显示账号或敏感字段。");
        DefaultListModel<String> notes=new DefaultListModel<>();
        notes.addElement("有问题的行和重复账号会在这里列出行号。");
        JList<String> details=new JList<>(notes);
        details.setFont(f(13,false));details.setFixedCellHeight(26);
        details.setBackground(PAPER);details.setForeground(INK);
        details.setSelectionBackground(PAPER);details.setSelectionForeground(INK);
        details.setBorder(new EmptyBorder(6,10,6,10));
        JScrollPane scroll=new JScrollPane(details);
        scroll.setBorder(null);
        JButton save=primary("确认导入",()->{
            if (screen!=generation || busy || pending==null || pending.rows.isEmpty()) return;
            Vault session=vault;
            int count=pending.rows.size(), skipped=pending.skipped.size();
            List<Vault.Entry> next=new ArrayList<>(pending.rows);
            next.addAll(session.rows);
            runTask("正在加密保存…",()->session.update(next), updated->{
                vault=updated;query="";page=0;listing();
                notice("已加密导入 "+count+" 条，跳过 "+skipped+" 条。",false);
            });
        });
        save.setEnabled(false);
        Runnable paste=()->{
            if (screen!=generation || busy || vault==null) return;
            pending=null;save.setEnabled(false);notes.clear();resetStatus();
            result.setText("没有待导入的记录，请重新粘贴。");
            try {
                Object data=clipboard.getData(DataFlavor.stringFlavor);
                if (!(data instanceof String text)) throw new Vault.Problem("请先复制纯文本。");
                if (screen!=generation || vault==null) return;
                Batch preview=Batch.parse(text,vault.rows);
                result.setText(preview.summary());
                if (preview.skipped.isEmpty()) notes.addElement("格式检查通过，可以确认导入。");
                else notes.addAll(preview.skipped);
                if (!preview.rows.isEmpty()) {
                    pending=preview;
                    save.setEnabled(true);
                } else notice("没有可导入的记录，请检查上方的行号。",true);
            } catch (Vault.Problem e) {
                notice(e.getMessage(),true);
            } catch (java.io.IOException | UnsupportedFlavorException | IllegalStateException e) {
                notice("无法读取剪贴板文本，请复制后重试。",true);
            }
        };
        JButton pasteButton=action("粘贴并检查     Ctrl + V",paste);
        pasteButton.setName("paste-batch");
        // A focused list would normally intercept Ctrl+V, so bind it there as well.
        key(s,"ctrl V",paste);
        details.getInputMap().put(KeyStroke.getKeyStroke("ctrl V"),"ctrl V");
        details.getActionMap().put("ctrl V",s.getActionMap().get("ctrl V"));
        s.line(pasteButton,47);s.space(16);
        s.line(result,28);s.space(6);s.line(scroll,122);s.space(8);
        s.line(caption("同名账号保留原记录。再次粘贴会替换本次预览。"),24);
        s.add(Box.createVerticalGlue());
        cancel=this::home;
        s.line(group(action("取消",cancel),save),46);
        card(s,pasteButton);
    }
    private void editor(int index) {
        boolean fresh=index<0;
        Vault session=vault;
        Vault.Entry old=fresh?null:session.rows.get(index);
        switchPage(false,"敏感字段默认遮盖。邮箱链接仅保存和复制，不会自动访问。");
        Stack s=new Stack();
        JTextField name=track(input("name","例如，工作邮箱",false));
        JTextField user=track(input("account","邮箱、用户名或手机号",false));
        JPasswordField pass=track(password("password","登录密码"));
        JPasswordField secret=track(password("secret","Base32 密钥或 otpauth:// 链接"));
        JPasswordField link=track(password("link","邮箱验证码获取链接（选填）"));
        if(!fresh){
            name.setText(old.name());user.setText(old.account());
            pass.setText(old.password());secret.setText(old.secret());link.setText(old.link());
        }
        s.line(title(fresh?"添加账号":"编辑账号"),31);s.space(5);
        JButton copyKey=action("复制密钥",()->copy(value(secret),"2FA 密钥"));
        changed(secret,()->copyKey.setEnabled(secret.getDocument().getLength()!=0));
        copyKey.setEnabled(!value(secret).isEmpty());
        String[] labels={"账号","密码","2FA 密钥","邮箱验证码获取链接","平台或名称（选填）"};
        JTextField[] fields={user,pass,secret,link,name};
        for(int i=0;i<5;i++) {
            s.line(i==2?row(fieldLabel(labels[i]),copyKey):fieldLabel(labels[i]),i==2?29:22);
            s.space(3);s.line(fields[i],40);s.space(7);
        }
        s.add(Box.createVerticalGlue());
        Runnable commit=()->{
            if(busy)return;
            Vault.Entry row;
            try {
                row=new Vault.Entry(name.getText(),user.getText(),value(pass),value(secret),value(link));
            } catch(IllegalArgumentException e){notice(e.getMessage(),true); return;}
            ArrayList<Vault.Entry> next=new ArrayList<>(session.rows);
            if(fresh)next.add(0,row);else next.set(index,row);
            runTask("正在加密保存…",()->session.update(next),v->{
                vault=v;query="";page=fresh?0:index/PAGE;listing();
                notice("账号已加密保存。",false);
            });
        };
        name.addActionListener(e->commit.run());
        JButton cancelEdit=action("取消",this::home);
        JButton save=primary("保存账号",commit);
        if(fresh)s.line(group(cancelEdit,save),46);
        else {
            JButton remove=action("删除账号",()->confirmDelete(index));
            style(remove,new Color(0xffefed),RED);
            s.line(group(remove,cancelEdit,save),46);
        }
        cancel=this::home;
        card(s,user);
    }
    private void confirmDelete(int index) {
        Vault session=vault;
        Vault.Entry item=session.rows.get(index);
        switchPage(false,"加密备份中的旧记录不会随之删除");
        Stack s=new Stack();s.add(Box.createVerticalGlue());
        s.line(title("确定要删除这条账号记录吗？"),35);s.space(12);
        if(!item.name().isEmpty())s.line(fieldLabel(item.name()),28);
        s.line(fieldLabel(item.account()),28);s.space(10);
        s.line(caption("本地保存的账号、密码、2FA 密钥和邮箱链接将一起删除。"),27);
        s.space(25);
        JButton del=primary("确认删除",()->{
            ArrayList<Vault.Entry> next=new ArrayList<>(session.rows);next.remove(index);
            runTask("正在更新账号库…",()->session.update(next),v->{vault=v;listing();notice("记录已删除。",false);});
        });style(del,RED,WHITE);
        cancel=()->editor(index);
        JButton back=action("取消",cancel);
        s.line(group(back,del),44);s.add(Box.createVerticalGlue());
        card(s,back);
    }
    private JFileChooser chooser(String title) {
        JFileChooser c=new JFileChooser();
        c.setDialogTitle(title);c.setFileSelectionMode(JFileChooser.FILES_ONLY);
        c.setFileFilter(new FileNameExtensionFilter("本地 2FA 加密备份 (*.2fav)","2fav"));
        return c;
    }
    private void backup() {
        long job=generation;
        JFileChooser pick=chooser("导出加密备份");
        String stamp=LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        pick.setSelectedFile(new java.io.File("2FA-"+stamp+".2fav"));
        if(pick.showSaveDialog(this)!=JFileChooser.APPROVE_OPTION || job!=generation || vault==null)return;
        Path chosen=pick.getSelectedFile().toPath();
        Path dest=chosen.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".2fav")?chosen:Path.of(chosen+".2fav");
        Vault session=vault;
        runTask("正在导出…",()->{session.export(dest);return true;},v->notice("已导出加密备份，请保管好文件和主密码。",false));
    }
    private void chooseBackup(boolean merge) {
        long job=generation;
        JFileChooser pick=chooser(merge?"选择要导入的加密备份":"从加密备份恢复");
        if (pick.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION || job!=generation)return;
        importScreen(pick.getSelectedFile().toPath(),merge);
    }
    void importScreen(Path source,boolean merge) {
        Vault session=vault;
        switchPage(false,"只有主密码正确并通过完整性验证的备份才会被导入");
        Stack s=new Stack();s.add(Box.createVerticalGlue());
        s.line(title(merge?"导入加密备份":"从备份恢复账号库"),38);s.space(12);
        s.line(fieldLabel(source.getFileName().toString()),28);
        s.line(caption(merge?"保留现有记录和当前主密码，完全相同的记录会跳过。":
            "恢复后，使用这份备份的主密码解锁账号库。"),30);
        s.space(24);
        JPasswordField code=track(password("backupPass","输入导出时使用的主密码"));
        s.field("备份主密码",code);s.space(13);
        Runnable submit=()->{
            char[] pass=code.getPassword();
            code.setText("");
            runTask("正在验证加密备份…",()->merge?session.merge(source,pass):Vault.restore(file,source,pass),
                v->{
                    int n=v.rows.size()-(merge?session.rows.size():0);
                    vault=v;query="";page=0;listing();
                    notice("已"+(merge?"新增 ":"恢复 ")+n+" 条记录。",false);
                },pass);
        };
        code.addActionListener(e->submit.run());cancel=this::home;
        s.line(group(action("取消",cancel),primary(merge?"合并导入":"恢复账号库",submit)),46);
        s.add(Box.createVerticalGlue());
        card(s,code);
    }
    private void changeMaster() {
        Vault session=vault;
        switchPage(false,"修改后请重新导出加密备份");
        Stack s=new Stack();
        s.add(Box.createVerticalGlue());
        s.line(title("修改主密码"),35);s.space(6);
        s.line(caption("已导出的旧备份仍需使用原来的主密码。"),28);s.space(16);
        JPasswordField old=track(password("old","当前使用的主密码"));
        JPasswordField next=track(password("new","至少 12 个字符"));
        JPasswordField again=track(password("confirm","再次输入新主密码"));
        s.field("当前主密码",old);s.field("新主密码",next);s.field("确认新主密码",again);
        Runnable submit=()->{
            char[] second=again.getPassword(), first=next.getPassword();
            boolean ok=Arrays.equals(first,second);Arrays.fill(second,'\0');
            if (!ok) {Arrays.fill(first,'\0');notice("两次输入的新主密码不一致。",true);return;}
            char[] previous=old.getPassword();old.setText("");next.setText("");again.setText("");
            runTask("正在更新加密保护…",()->session.change(previous,first),
                v->{vault=v;listing();notice("主密码已修改，请重新导出备份。",false);},previous,first);
        };
        cancel=this::home;again.addActionListener(e->submit.run());s.space(6);
        s.line(group(action("取消",cancel),primary("确认修改",submit)),46);s.add(Box.createVerticalGlue());
        card(s,old);
    }
    private void help() {
        String tip="""
            账号管理
            首次使用请设置至少 12 个字符的独立主密码。忘记后无法找回。
            账号、密码、2FA 密钥、邮箱链接分别保存。链接不会自动打开。
            可直接复制动态码。「查看」最多显示 8 秒。Ctrl + F 搜索账号。

            批量导入
            每行粘贴 账号----密码----2FA----邮箱验证码获取链接。
            检查行号后确认导入。同名账号会跳过，链接后的说明会忽略。

            隐私与锁定
            主密码用于加密账号库。能解锁的人可同时取得密码和 2FA 密钥。
            按 Ctrl + L、切换到临时计算或 5 分钟无操作会锁定账号库。
            锁定会放弃未保存的编辑，不会清空 Windows 剪贴板或其历史。

            临时计算
            支持 Base32 密钥和 otpauth:// 链接。TOTP 使用 SHA-1、6 位、
            30 秒周期，取决于本机时间。临时输入不会写入账号库。

            加密备份
            请定期导出 .2fav 备份。迁移到新电脑时可在首次使用界面恢复。
            有账号库时请先解锁再合并导入，旧备份仍需使用原主密码。

            本机账号库位置
            %LOCALAPPDATA%\\Local2FA\\accounts.2fav""";
        JOptionPane.showMessageDialog(this,tip,"使用说明",JOptionPane.PLAIN_MESSAGE);
    }
}
