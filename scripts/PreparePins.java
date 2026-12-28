package com.ravi.wallet;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static com.ravi.wallet.PinCodec.Type.*;

public class PreparePins {
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]);
        var codec=new PinCodec(Files.readAllLines(Path.of(".env")).stream()
                .filter(s->s.startsWith("PIN_PEPPER=")).findFirst().orElseThrow().substring(11));
        var input=new BufferedReader(new InputStreamReader(System.in));
        var rows=input.lines().toList();
        if(rows.isEmpty()) throw new IllegalStateException("Expected legacy wallets");
        try(var csv=Files.newBufferedWriter(out.resolve("wallet-pins.csv"),StandardOpenOption.CREATE_NEW);
            var hashes=Files.newBufferedWriter(out.resolve("hashes.tsv"),StandardOpenOption.CREATE_NEW)) {
            csv.write("fullName,mobile,mpin,transactionPin\n");
            rows.parallelStream().forEach(line->{
                var parts=line.split("\t",3);
                var id=UUID.fromString(parts[0]);
                String m=PinCodec.generate(), t;
                do { t=PinCodec.generate(); } while(m.equals(t));
                String mh=codec.encode(id,MPIN,m), th=codec.encode(id,TRANSACTION,t);
                if(!codec.matches(id,MPIN,m,mh) || !codec.matches(id,TRANSACTION,t,th))
                    throw new IllegalStateException("Hash verification failed");
                String name=parts[2].replace("\"","\"\"").replaceFirst("^([=+@-])","'$1");
                synchronized(csv) {
                    try {
                        csv.write("\""+name+"\","+parts[1]+","+m+","+t+"\n");
                        hashes.write(id+"\t"+mh+"\t"+th+"\n");
                    } catch(IOException e) { throw new UncheckedIOException(e); }
                }
            });
        }
        System.out.println("Prepared and verified both credentials for "+rows.size()+" wallets");
    }
}
