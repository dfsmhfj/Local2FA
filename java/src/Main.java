import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.List;
import javax.swing.*;

public final class Main {
    public static void main(String[] args) {
        SwingUtilities.invokeLater(()->{
            Ui.setup();
            String root=System.getenv("LOCALAPPDATA");
            if (root==null || root.isBlank()) root=Path.of(System.getProperty("user.home"),"AppData","Local").toString();
            App app=new App(Path.of(root,"Local2FA","accounts.2fav"),Toolkit.getDefaultToolkit().getSystemClipboard());
            JFrame frame=new JFrame("2FA 账号管理器");
            frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
            frame.setIconImages(List.of(Ui.logo(16),Ui.logo(24),Ui.logo(32),Ui.logo(48),Ui.logo(64),Ui.logo(128)));
            JScrollPane rootView=new JScrollPane(app,ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            rootView.setBorder(null);rootView.getVerticalScrollBar().setUnitIncrement(30);
            frame.setContentPane(rootView);
            frame.pack();
            Rectangle area=GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            frame.setMinimumSize(new Dimension(Math.min(540,area.width),Math.min(525,area.height)));
            frame.setSize(Math.min(frame.getWidth()+2,area.width),Math.min(frame.getHeight(),area.height));
            frame.setLocationRelativeTo(null);
            Timer timer=new Timer(250,e->app.tick());
            timer.setCoalesce(true);
            Toolkit.getDefaultToolkit().addAWTEventListener(e->{
                if (e.getID()==KeyEvent.KEY_PRESSED || e.getID()==MouseEvent.MOUSE_PRESSED ||
                    e.getID()==MouseEvent.MOUSE_WHEEL) app.active();
            },AWTEvent.KEY_EVENT_MASK|AWTEvent.MOUSE_EVENT_MASK|AWTEvent.MOUSE_WHEEL_EVENT_MASK);
            frame.addWindowListener(new WindowAdapter() {
                @Override public void windowActivated(WindowEvent event) {app.tick();}
                @Override public void windowClosing(WindowEvent event) {timer.stop();app.shutdown();}
            });
            frame.setVisible(true);timer.start();
        });
    }
}
