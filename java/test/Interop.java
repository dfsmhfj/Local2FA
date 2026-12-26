import java.nio.file.*;
import java.util.List;
import java.util.Arrays;
public class Interop {
    static void check(boolean test) { if(!test)throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        String key="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        Totp t=new Totp(key);
        long[] times={59,1111111109,1111111111,1234567890,2000000000,20000000000L};
        String[] codes={"287082","081804","050471","005924","279037","353130"};
        for(int i=0;i<times.length;i++)check(t.code(times[i]*1000).equals(codes[i]));
        check(new Totp("otpauth://totp/Test?secret="+key).code(59000).equals("287082"));
        Path file=Path.of(args[1]);
        char[] pass="Interop-示例-only-123".toCharArray();
        Vault.Entry a=new Vault.Entry("样例甲","alice@example.invalid"," test value! ",key,"https://example.invalid/code?x=1");
        if(args[0].equals("write")){
            Vault v=Vault.create(file,pass);
            Vault newer=v.update(List.of(a));
            check(newer.rows.get(0).equals(a));
            boolean conflict=false;
            try {v.update(List.of());} catch(Vault.Problem e){conflict=true;}
            check(conflict);
            byte[] bytes=Files.readAllBytes(file);
            for(String v1:List.of(a.name(),a.account(),a.password(),a.secret(),a.link(),new String(pass)))
                check(!new String(bytes,java.nio.charset.StandardCharsets.UTF_8).contains(v1));
            Path wrong=file.resolveSibling("tampered.2fav");
            bytes[bytes.length-1]^=1;
            Files.write(wrong,bytes,StandardOpenOption.CREATE_NEW);
            boolean rejected=false;
            try {Vault.open(wrong,pass);} catch(Vault.Problem e){rejected=true;}
            check(rejected);
        } else {
            Vault actual=Vault.open(file,pass);
            check(actual.rows.size()==2 && actual.rows.get(0).equals(a));
            check(actual.rows.get(1).equals(new Vault.Entry("样例乙","bob@example.invalid","test!","JBSWY3DPEHPK3PXP","")));
        }
        Arrays.fill(pass,'\0');
        System.out.println("PASS Java "+args[0]+" and 6 RFC vectors");
    }
}
