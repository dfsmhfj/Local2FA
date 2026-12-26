import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;
import javax.imageio.ImageIO;

public class Pack {
    static void include(JarOutputStream jar, String name, byte[] bytes) throws Exception {
        jar.putNextEntry(new JarEntry(name));
        jar.write(bytes);
        jar.closeEntry();
    }
    public static void main(String[] args)throws Exception {
        Manifest mf=new Manifest();
        mf.getMainAttributes().putValue("Manifest-Version","1.0");
        mf.getMainAttributes().putValue("Main-Class","Main");
        mf.getMainAttributes().putValue("Multi-Release","true");
        try(JarOutputStream out=new JarOutputStream(Files.newOutputStream(Path.of("local2fa.jar")),mf);
            ZipFile lib=new ZipFile("lib/flatlaf.jar")) {
            out.setLevel(9);
            for(Path p:Files.list(Path.of("build")).filter(f->f.toString().endsWith(".class")).sorted().toList())
                include(out,p.getFileName().toString(),Files.readAllBytes(p));
            for(ZipEntry e:Collections.list(lib.entries())) {
                String name=e.getName();
                if (e.isDirectory() || name.endsWith("module-info.class") || name.equals("META-INF/MANIFEST.MF")
                        ||name.contains("/natives/")) continue;
                try(InputStream in=lib.getInputStream(e)){ include(out,name,in.readAllBytes()); }
            }
            include(out,"META-INF/LICENSE-launch4j.txt",Files.readAllBytes(Path.of("l4j/launch4j-3.50-workdir-win32/head/LICENSE.txt")));
        }
        int[] sizes={16,24,32,48,64,128,256};
        ByteBuffer head=ByteBuffer.allocate(6+16*sizes.length).order(ByteOrder.LITTLE_ENDIAN);
        head.putShort((short)0).putShort((short)1).putShort((short)sizes.length);
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        for(int size:sizes){
            ByteArrayOutputStream b=new ByteArrayOutputStream();
            ImageIO.write(Ui.logo(size),"png",b);
            head.put((byte)size).put((byte)size).putShort((short)0).putShort((short)1).putShort((short)32);
            head.putInt(b.size()).putInt(head.capacity()+data.size());data.write(b.toByteArray());
        }
        try(OutputStream icon=Files.newOutputStream(Path.of("app.ico"))){icon.write(head.array());data.writeTo(icon);}
    }
}
