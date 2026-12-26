import com.formdev.flatlaf.FlatLightLaf;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.awt.event.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.*;

class Ui extends JPanel {
    static final Color PAPER = new Color(0xf4f8f6), INK = new Color(0x143331),
        GRAY = new Color(0x536e69), GREEN = new Color(0x00785f), LIGHT = new Color(0xe3f4ed),
        LINE = new Color(0xd9e5e0), RED = new Color(0xbc413b), WHITE=Color.WHITE;
    static final String FACE="Microsoft YaHei UI";
    static Font f(int size, boolean bold) {
        return new Font(FACE, bold?Font.BOLD:Font.PLAIN, size);
    }
    static void setup() {
        System.setProperty("flatlaf.useNativeLibrary","false");
        System.setProperty("swing.aatext","true");
        FlatLightLaf.setup();
        UIManager.put("defaultFont", f(14,false));
        UIManager.put("Component.arc", 14);
        UIManager.put("Button.arc", 16);
        UIManager.put("TextComponent.arc", 16);
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("Component.focusColor", GREEN);
        UIManager.put("Component.focusedBorderColor",GREEN);
        UIManager.put("Component.borderColor",new Color(0xc8d9d3));
        UIManager.put("TextField.placeholderForeground",new Color(0x778b85));
        UIManager.put("TextField.margin",new Insets(5,12,5,10));
        UIManager.put("PasswordField.margin",new Insets(5,12,5,8));
        UIManager.put("PasswordField.showRevealButton",true);
        UIManager.put("ScrollBar.width",10);
        UIManager.put("ScrollBar.showButtons",false);
        UIManager.put("ScrollBar.thumbArc",12);
        UIManager.put("ScrollBar.thumb",new Color(0xbcd1c9));
        UIManager.put("ScrollBar.track",PAPER);
        UIManager.put("Component.hideMnemonics",true);
    }
    static Graphics2D draw(Graphics g) {
        Graphics2D p=(Graphics2D)g.create();
        p.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        p.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return p;
    }
    static BufferedImage logo(int size) {
        BufferedImage image=new BufferedImage(size,size,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g=draw(image.getGraphics());
        g.scale(size/64.0,size/64.0);
        g.setPaint(new GradientPaint(0,0,new Color(0x15aa87),50,58,new Color(0x00614f)));
        g.fillRoundRect(0,0,64,64,19,19);
        g.setColor(WHITE);
        g.setStroke(new BasicStroke(3.6f,1,1));
        Path2D path=new Path2D.Double();
        path.moveTo(32,10);
        path.quadTo(41,16,50,17);
        path.lineTo(50,30);
        path.quadTo(50,45,32,54);
        path.quadTo(14,45,14,30);
        path.lineTo(14,17);
        path.quadTo(23,16,32,10);
        path.closePath();
        g.draw(path);
        g.drawPolyline(new int[]{24,30,41},new int[]{31,37,25},3);
        g.dispose();
        return image;
    }
    static JLabel label(String s,int size,boolean bold,Color c) {
        JLabel l=new JLabel();
        l.putClientProperty("html.disable",true);
        l.setFont(f(size,bold)); l.setForeground(c); l.setText(s);
        l.setMinimumSize(new Dimension(0,l.getPreferredSize().height));
        return l;
    }
    static JLabel title(String s) { return label(s,19,true,INK); }
    static JLabel caption(String s) { return label(s,13,false,GRAY); }
    static JLabel fieldLabel(String s) { return label(s,14,true,INK); }
    static JPanel box(LayoutManager layout) {
        JPanel p=new JPanel(layout); p.setOpaque(false); return p;
    }
    static JPanel row(Component center, Component right) {
        JPanel p=box(new BorderLayout(9,0));
        if (center!=null) p.add(center,BorderLayout.CENTER);
        if (right!=null) p.add(right,BorderLayout.EAST);
        return p;
    }
    static JPanel group(Component... items) {
        JPanel p=box(new GridLayout(1,items.length,8,0));
        for (Component item:items) p.add(item);
        return p;
    }
    static final class Stack extends JPanel {
        Stack() {
            setLayout(new BoxLayout(this,BoxLayout.Y_AXIS)); setOpaque(false);
        }
        void space(int h) {add(Box.createVerticalStrut(h));}
        void line(JComponent c,int height) {
            c.setAlignmentX(LEFT_ALIGNMENT);
            c.setPreferredSize(new Dimension(Math.max(c.getPreferredSize().width,1),height));
            c.setMaximumSize(new Dimension(Integer.MAX_VALUE,height));
            c.setMinimumSize(new Dimension(0,height));
            add(c);
        }
        void field(String label,JTextField input) {
            line(fieldLabel(label),22); space(5); line(input,44); space(13);
        }
    }
    static class Surface extends JPanel {
        final Color fill;
        final int radius;
        Surface(LayoutManager layout,int radius,Color fill,int y,int x) {
            super(layout);
            this.radius=radius; this.fill=fill;
            setOpaque(false);
            setBorder(new EmptyBorder(y,x,y,x));
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D p=draw(g);
            p.setColor(fill);
            p.fillRoundRect(0,0,getWidth()-1,getHeight()-1,radius,radius);
            if (fill.equals(WHITE)) {
                p.setColor(LINE); p.drawRoundRect(0,0,getWidth()-1,getHeight()-1,radius,radius);
            }
            p.dispose();
        }
    }
    static void style(JButton b,Color bg,Color fg) {
        b.setBackground(bg); b.setForeground(fg);
        String border=String.format("#%06x",bg.getRGB()&0xffffff);
        b.putClientProperty("FlatLaf.style","borderColor: "+border+"; focusedBorderColor: #4eb799; "+
            "hoverBackground: "+(bg.equals(GREEN)?"#006650":bg.equals(RED)?"#a42d2d":"#dcefe7")+
            "; pressedBackground: "+(bg.equals(GREEN)?"#005446":bg.equals(RED)?"#952d26":"#cce9dc")+"; innerFocusWidth: 0");
    }
    static JButton action(String text, Runnable run) {
        JButton b=new JButton(text);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setMargin(new Insets(3,11,3,11));
        b.setFont(f(13,false)); b.addActionListener(e->run.run());
        style(b,PAPER,GREEN); return b;
    }
    static JButton primary(String text,Runnable run) {
        JButton b=action(text,run); style(b,GREEN,WHITE); b.setFont(f(15,true)); return b;
    }
    static JTextField input(String name,String placeholder,boolean hidden) {
        JTextField c=hidden?new JPasswordField():new JTextField();
        c.setFont(f(15,false)); c.setName(name);
        c.getAccessibleContext().setAccessibleName(placeholder);
        c.putClientProperty("JTextField.placeholderText",placeholder);
        c.setForeground(INK);
        if (hidden) ((JPasswordField)c).setEchoChar('●');
        return c;
    }
    static JPasswordField password(String name,String placeholder) {
        return (JPasswordField)input(name,placeholder,true);
    }
    static void changed(JTextField c, Runnable r) {
        c.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {r.run();}
            public void removeUpdate(DocumentEvent e) {r.run();}
            public void changedUpdate(DocumentEvent e) {r.run();}
        });
    }
    static void key(JComponent c,String shortcut,Runnable fn) {
        c.getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(shortcut),shortcut);
        c.getActionMap().put(shortcut,new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {fn.run();}
        });
    }
    static String value(JPasswordField f) {
        char[] a=f.getPassword();
        try {return new String(a);} finally {java.util.Arrays.fill(a,'\0');}
    }

    static final class Ticket extends JComponent {
        String code="";
        int left=30;
        @Override protected void paintComponent(Graphics g) {
            Graphics2D p=draw(g);
            int w=getWidth(),h=getHeight();
            p.setPaint(new GradientPaint(0,10,new Color(0x0b3837),w,h,new Color(0x0f6457)));
            p.fillRoundRect(0,0,w,h,30,30);
            p.clip(new RoundRectangle2D.Double(0,0,w,h,30,30));
            p.setStroke(new BasicStroke(.85f));
            p.setColor(new Color(129,255,212,36));
            for(int i=0;i<25;i++) {
                Path2D a=new Path2D.Double();
                a.moveTo(12,h+5);
                a.curveTo(w*.4,h+i*3,w*.4,h-100+i*3,w*.7,h-25+i*2);
                a.curveTo(w*.9,h+38,w*.85,i*4,w+10,i*6-25);
                p.draw(a);
            }
            p.setColor(new Color(0xd6f0e6)); p.setFont(f(15,false));
            p.drawString("当前验证码",26,40);
            p.setFont(new Font("Consolas",Font.BOLD,w<450?46:58));
            p.setColor(code.isEmpty()?new Color(0xafd1c8):WHITE);
            p.drawString(code.isEmpty()?"--- ---":code.substring(0,3)+" "+code.substring(3),24,h/2+18);
            p.setFont(f(13,false)); p.setColor(new Color(0xc6e1d9));
            p.drawString("TOTP   ·   每 30 秒自动更新",26,h-24);
            int x=w-79,y=h/2,r=48;
            p.setColor(new Color(0x0c4a43));p.fillOval(x-r,y-r,r*2,r*2);
            p.setStroke(new BasicStroke(5,1,1));p.setColor(new Color(0x356b65));
            p.drawOval(x-r,y-r,2*r,2*r);
            p.setColor(new Color(left>5?0x74edc2:0xffcf82));
            p.drawArc(x-r,y-r,2*r,2*r,90,-12*left);
            p.setColor(WHITE);p.setFont(new Font("Consolas",Font.BOLD,33));
            String n=String.valueOf(left);
            p.drawString(n,x-p.getFontMetrics().stringWidth(n)/2,y+6);
            p.setFont(f(12,false));p.drawString("秒",x-6,y+26);
            p.dispose();
        }
    }
}
