package com.wms.service.impl;

import com.wms.common.PasswordUtils;
import com.wms.entity.User;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UserServiceImplTest {

    @Test
    void updatePassword_legacyMd5UpgradesToBcrypt() {
        UserServiceImpl service = spy(new UserServiceImpl());
        User user = new User();
        user.setId(1);
        user.setPassword("e10adc3949ba59abbe56e057f20f883e"); // MD5("123456")
        doReturn(user).when(service).getById(1);
        doReturn(true).when(service).updateById(any(User.class));

        boolean result = service.updatePassword(1, "123456", "abc12345");

        assertTrue(result);
        assertTrue(user.getPassword().startsWith("$2"), "新密码应存为BCrypt哈希");
        assertTrue(PasswordUtils.verify("abc12345", user.getPassword()));
    }

    @Test
    void updatePassword_bcryptOldPasswordSupported() {
        UserServiceImpl service = spy(new UserServiceImpl());
        User user = new User();
        user.setId(1);
        user.setPassword(PasswordUtils.encode("123456"));
        doReturn(user).when(service).getById(1);
        doReturn(true).when(service).updateById(any(User.class));

        assertTrue(service.updatePassword(1, "123456", "abc12345"));
        assertTrue(PasswordUtils.verify("abc12345", user.getPassword()));
    }

    @Test
    void updatePassword_wrongOldPasswordThrows() {
        UserServiceImpl service = spy(new UserServiceImpl());
        User user = new User();
        user.setId(1);
        user.setPassword(PasswordUtils.encode("123456"));
        doReturn(user).when(service).getById(1);

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.updatePassword(1, "wrongpwd", "abc12345"));
        assertEquals("原密码错误", ex.getMessage());
        verify(service, never()).updateById(any(User.class));
    }

    @Test
    void updatePassword_userMissingThrows() {
        UserServiceImpl service = spy(new UserServiceImpl());
        doReturn(null).when(service).getById(99);

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> service.updatePassword(99, "123456", "abc12345"));
        assertEquals("用户不存在", ex.getMessage());
    }
}
