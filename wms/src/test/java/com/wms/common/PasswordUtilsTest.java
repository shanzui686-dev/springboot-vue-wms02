package com.wms.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PasswordUtilsTest {

    @Test
    void encode_generatesBcryptHash() {
        String hash = PasswordUtils.encode("123456");
        assertTrue(hash.startsWith("$2"), "BCrypt哈希应以$2开头");
        assertEquals(60, hash.length(), "BCrypt哈希固定60字符");
    }

    @Test
    void encode_usesSalt_samePasswordDifferentHash() {
        assertNotEquals(PasswordUtils.encode("123456"), PasswordUtils.encode("123456"),
                "加盐后同一密码应产生不同哈希");
    }

    @Test
    void verify_bcryptHit() {
        String hash = PasswordUtils.encode("123456");
        assertTrue(PasswordUtils.verify("123456", hash));
        assertFalse(PasswordUtils.verify("654321", hash));
    }

    @Test
    void verify_legacyMd5Hit() {
        // MD5("123456") 固定值，模拟存量旧数据
        String legacyMd5 = "e10adc3949ba59abbe56e057f20f883e";
        assertTrue(PasswordUtils.verify("123456", legacyMd5));
        assertFalse(PasswordUtils.verify("654321", legacyMd5));
    }

    @Test
    void verify_legacyPlaintextHit() {
        // complete_test_data.sql 遗留明文
        assertTrue(PasswordUtils.verify("123456", "123456"));
        assertFalse(PasswordUtils.verify("654321", "123456"));
    }

    @Test
    void isBcrypt_detectsFormat() {
        assertTrue(PasswordUtils.isBcrypt(PasswordUtils.encode("123456")));
        assertFalse(PasswordUtils.isBcrypt("e10adc3949ba59abbe56e057f20f883e"));
        assertFalse(PasswordUtils.isBcrypt("123456"));
        assertFalse(PasswordUtils.isBcrypt(null));
    }

    @Test
    void verify_nullSafe() {
        assertFalse(PasswordUtils.verify(null, "e10adc3949ba59abbe56e057f20f883e"));
        assertFalse(PasswordUtils.verify("123456", null));
    }
}
