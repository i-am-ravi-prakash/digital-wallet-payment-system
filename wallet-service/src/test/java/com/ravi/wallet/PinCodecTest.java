package com.ravi.wallet;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ravi.wallet.PinCodec.Type.*;

class PinCodecTest {
    @Test void policy() {
        for(String value:new String[]{"000000","123456","654321","212121","123123","22222","abcdef","１２３４５６"})
            assertFalse(PinCodec.strong(value));
        assertTrue(PinCodec.strong("037521"));
        for(int i=0;i<100;i++) assertTrue(PinCodec.strong(PinCodec.generate()));
    }

    @Test void hashesAreSaltedAndScoped() {
        var codec=new PinCodec("t".repeat(48));
        var wallet=UUID.randomUUID();
        var hash=codec.encode(wallet,MPIN,"037521");
        assertNotEquals(hash,codec.encode(wallet,MPIN,"037521"));
        assertTrue(codec.matches(wallet,MPIN,"037521",hash));
        assertFalse(codec.matches(wallet,TRANSACTION,"037521",hash));
        assertFalse(codec.matches(UUID.randomUUID(),MPIN,"037521",hash));
        assertFalse(new PinCodec("u".repeat(48)).matches(wallet,MPIN,"037521",hash));
    }
}
