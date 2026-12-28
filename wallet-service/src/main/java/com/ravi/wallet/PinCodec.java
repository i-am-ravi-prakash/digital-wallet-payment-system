package com.ravi.wallet;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

final class PinCodec {
    enum Type { MPIN, TRANSACTION }
    private final SecretKeySpec key;
    private final BCryptPasswordEncoder bcrypt=new BCryptPasswordEncoder(10);
    private static final SecureRandom RNG=new SecureRandom();
    private static final Set<String> COMMON=Set.of("123123","112233","121212","654321","123456",
            "123321","123654","111222","159753","258025","147258","696969","102030","000001");

    PinCodec(String pepper) {
        if(pepper.length()<32) throw new IllegalArgumentException("Missing PIN pepper");
        key=new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8),"HmacSHA256");
    }

    static boolean strong(String pin) {
        return pin!=null && pin.matches("[0-9]{6}") && !COMMON.contains(pin)
            && !"012345678901234".contains(pin) && !"987654321098765".contains(pin)
            && !pin.substring(0,2).repeat(3).equals(pin) && !pin.substring(0,3).repeat(2).equals(pin);
    }

    static String generate() {
        String pin;
        do { pin=Integer.toString(100000+RNG.nextInt(900000)); } while(!strong(pin));
        return pin;
    }

    private String keyed(UUID wallet,Type type,String pin) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(key);
            return Base64.getEncoder().encodeToString(mac.doFinal(
                    (wallet+"|"+type+"|"+pin).getBytes(StandardCharsets.UTF_8)));
        } catch(GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    String encode(UUID wallet,Type type,String pin) { return bcrypt.encode(keyed(wallet,type,pin)); }
    boolean matches(UUID wallet,Type type,String pin,String hash) {
        return bcrypt.matches(keyed(wallet,type,pin),hash);
    }
}
