package com.wms.common;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 密码工具类：密码加密与校验的唯一出入口
 * 新密码一律走 {@link #encode(String)}（BCrypt加盐）；
 * {@link #verify(String, String)} 兼容存量 MD5/明文数据，仅用于校验比对
 */
public class PasswordUtils {

    /** BCrypt 加密器（strength=10） */
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();

    /** BCrypt 哈希前缀 */
    private static final String BCRYPT_PREFIX = "$2";

    /** 32位十六进制（旧 MD5 哈希特征） */
    private static final String MD5_HEX_REGEX = "[0-9a-fA-F]{32}";

    private PasswordUtils() {
    }

    /**
     * BCrypt 加盐哈希（每次结果不同）
     * @param rawPassword 明文密码
     * @return BCrypt 哈希（$2开头，60字符）
     */
    public static String encode(String rawPassword) {
        return ENCODER.encode(rawPassword);
    }

    /**
     * 校验明文密码与存储值是否匹配（三级兼容：BCrypt -> 旧MD5 -> 明文）
     * @param rawPassword 明文密码
     * @param storedPassword 库中存储值
     * @return 是否匹配
     */
    public static boolean verify(String rawPassword, String storedPassword) {
        if (rawPassword == null || storedPassword == null) {
            return false;
        }
        if (isBcrypt(storedPassword)) {
            return ENCODER.matches(rawPassword, storedPassword);
        }
        if (storedPassword.matches(MD5_HEX_REGEX)) {
            return md5(rawPassword).equalsIgnoreCase(storedPassword);
        }
        // 存量明文（测试数据遗留）
        return storedPassword.equals(rawPassword);
    }

    /**
     * 判断存储值是否已是 BCrypt 哈希
     */
    public static boolean isBcrypt(String storedPassword) {
        return storedPassword != null && storedPassword.startsWith(BCRYPT_PREFIX);
    }

    /**
     * 仅供校验存量 MD5 数据比对使用，新密码禁用。
     * getBytes() 与旧 MD5 实现保持字节一致（平台默认编码），确保存量哈希可比对
     */
    private static String md5(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] messageDigest = md.digest(input.getBytes());
            StringBuilder hexString = new StringBuilder();
            for (byte b : messageDigest) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) {
                    hexString.append('0');
                }
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("密码校验异常", e);
        }
    }
}
