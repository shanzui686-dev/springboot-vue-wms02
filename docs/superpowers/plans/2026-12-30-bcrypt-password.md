# 密码加密 MD5 → BCrypt 改造 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 密码存储改用 BCrypt 加盐哈希，存量 MD5/明文密码在登录时自动升级，用户无感知。

**Architecture:** 新增独立工具类 `PasswordUtils`（encode/verify/isBcrypt，内含仅供存量比对的 MD5）作为唯一密码出入口；`UserController` 登录由"账号+密码等值查询"改为"按账号查用户→verify 校验→命中非 BCrypt 哈希则重哈希写回"；`UserServiceImpl.updatePassword` 同走 verify/encode。表结构不动（`password VARCHAR(100)` 已容纳 60 字符 BCrypt 哈希）。

**Tech Stack:** Java 8 / Spring Boot 3.2 / MyBatis-Plus / spring-security-crypto（BCryptPasswordEncoder）/ JUnit 5 + Mockito（spring-boot-starter-test）/ MySQL（localhost:3308/wms02）

---

## 文件结构总览

| 文件 | 动作 | 职责 |
|------|------|------|
| `wms/pom.xml` | 修改 | 加 spring-security-crypto 依赖（版本随 Boot 父 POM） |
| `wms/src/main/java/com/wms/common/PasswordUtils.java` | 新增 | 密码加密/校验唯一出入口 |
| `wms/src/test/java/com/wms/common/PasswordUtilsTest.java` | 新增 | PasswordUtils 单元测试 |
| `wms/src/test/java/com/wms/service/impl/UserServiceImplTest.java` | 新增 | updatePassword 单元测试（Mockito spy） |
| `wms/src/main/java/com/wms/controller/UserController.java` | 修改 | save/update 用 encode；login/jwtLogin 改"查账号→校验→自动升级"；删私有 MD5 |
| `wms/src/main/java/com/wms/service/impl/UserServiceImpl.java` | 修改 | updatePassword 走 verify/encode；删私有 MD5 |
| `CLAUDE.md` | 修改 | 补变更记录 |

**约定**：所有 `git add` 只加本任务列出的具体文件（工作区另有他人未提交改动，禁止 `git add -A`）。commit 尾部附：

```
Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
```

---

### Task 1: 引入 spring-security-crypto 依赖

**Files:**
- Modify: `wms/pom.xml`

- [ ] **Step 1: 添加依赖**

在 `wms/pom.xml` 的 `</dependencies>`（第 111 行）之前，即 JWT 依赖块之后，加入：

```xml
		<!-- BCrypt密码加密 -->
		<dependency>
			<groupId>org.springframework.security</groupId>
			<artifactId>spring-security-crypto</artifactId>
		</dependency>
```

- [ ] **Step 2: 验证依赖可解析、编译通过**

Run: `mvn -f wms/pom.xml compile`
Expected: `BUILD SUCCESS`（首次运行会下载 spring-security-crypto，出现 `Downloading ... spring-security-crypto-6.2.x.jar` 属正常）

- [ ] **Step 3: Commit**

```bash
git add wms/pom.xml
git commit -m "build: 引入 spring-security-crypto 依赖

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>"
```

---

### Task 2: PasswordUtils 工具类（TDD）

**Files:**
- Test: `wms/src/test/java/com/wms/common/PasswordUtilsTest.java`
- Create: `wms/src/main/java/com/wms/common/PasswordUtils.java`

- [ ] **Step 1: 写失败测试**

创建 `wms/src/test/java/com/wms/common/PasswordUtilsTest.java`：

```java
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
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -f wms/pom.xml test "-Dtest=PasswordUtilsTest"`
Expected: FAIL，编译错误 `找不到符号: 类 PasswordUtils`

- [ ] **Step 3: 实现 PasswordUtils**

创建 `wms/src/main/java/com/wms/common/PasswordUtils.java`：

```java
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
```

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -f wms/pom.xml test "-Dtest=PasswordUtilsTest"`
Expected: `Tests run: 7, Failures: 0, Errors: 0` + `BUILD SUCCESS`

- [ ] **Step 5: Commit**

```bash
git add wms/src/main/java/com/wms/common/PasswordUtils.java wms/src/test/java/com/wms/common/PasswordUtilsTest.java
git commit -m "feat: 新增 PasswordUtils 密码工具类（BCrypt加密+存量MD5/明文兼容校验）

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>"
```

---

### Task 3: UserServiceImpl.updatePassword 改造（TDD）

**Files:**
- Test: `wms/src/test/java/com/wms/service/impl/UserServiceImplTest.java`
- Modify: `wms/src/main/java/com/wms/service/impl/UserServiceImpl.java`

- [ ] **Step 1: 写失败测试**

创建 `wms/src/test/java/com/wms/service/impl/UserServiceImplTest.java`（用 Mockito spy 桩掉 MyBatis-Plus 的 getById/updateById，无需数据库）：

```java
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
```

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -f wms/pom.xml test "-Dtest=UserServiceImplTest"`
Expected: FAIL（当前实现按 MD5 比对，`updatePassword_legacyMd5UpgradesToBcrypt` 断言 `startsWith("$2")` 失败；其余用例可能部分通过）

- [ ] **Step 3: 重写 UserServiceImpl**

用以下内容**整体替换** `wms/src/main/java/com/wms/service/impl/UserServiceImpl.java`：

```java
package com.wms.service.impl;

import com.wms.common.PasswordUtils;
import com.wms.entity.User;
import com.wms.mapper.UserMapper;
import com.wms.service.UserService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * <p>
 * 用户服务实现类
 * </p>
 *
 * @author wms
 * @since 2026-03-08
 */
@Service
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements UserService {

    @Override
    public boolean updatePassword(Integer userId, String oldPassword, String newPassword) {
        // 根据userId查询用户
        User user = this.getById(userId);
        if (user == null) {
            throw new RuntimeException("用户不存在");
        }

        // 校验原密码（兼容存量MD5/明文）
        if (!PasswordUtils.verify(oldPassword, user.getPassword())) {
            throw new RuntimeException("原密码错误");
        }

        // 新密码用BCrypt加密后存储（本次修改即完成存量哈希升级）
        user.setPassword(PasswordUtils.encode(newPassword));
        return this.updateById(user);
    }

    @Override
    public boolean cancelAccount(Integer userId) {
        // 根据userId查询用户
        User user = this.getById(userId);
        if (user == null) {
            throw new RuntimeException("用户不存在");
        }

        // 将 isValid 设置为 'N' 表示账号已注销/停用
        user.setIsValid("N");
        return this.updateById(user);
    }

}
```

（相对原文件：删除 `java.security.MessageDigest`、`java.security.NoSuchAlgorithmException` 导入和私有 `MD5()` 方法，`updatePassword` 改用 `PasswordUtils.verify/encode`。）

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -f wms/pom.xml test "-Dtest=UserServiceImplTest"`
Expected: `Tests run: 4, Failures: 0, Errors: 0` + `BUILD SUCCESS`

- [ ] **Step 5: Commit**

```bash
git add wms/src/main/java/com/wms/service/impl/UserServiceImpl.java wms/src/test/java/com/wms/service/impl/UserServiceImplTest.java
git commit -m "refactor: 修改密码改用 BCrypt 校验与存储，兼容存量MD5

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>"
```

---

### Task 4: UserController save/update 改用 encode

**Files:**
- Modify: `wms/src/main/java/com/wms/controller/UserController.java`（save 方法 53-62 行、update 方法 63-72 行）

说明：控制器 web 层依赖 MyBatis-Plus 链式查询与运行时上下文，不写单测；核心逻辑已由 Task 2/3 单测覆盖，本任务以 `mvn compile` + Task 6 端到端验证兜底（Task 5 删除私有 MD5 前，login 仍用 MD5，属过渡状态）。

- [ ] **Step 1: 改 save 方法**

将 `save` 方法中的加密行（原 57-60 行）：

```java
            // 对密码进行MD5加密
            if(user.getPassword() != null && !user.getPassword().isEmpty()){
                user.setPassword(MD5(user.getPassword()));
            }
```

改为：

```java
            // 对密码进行BCrypt加密
            if(user.getPassword() != null && !user.getPassword().isEmpty()){
                user.setPassword(PasswordUtils.encode(user.getPassword()));
            }
```

- [ ] **Step 2: 改 update 方法**

将 `update` 方法中的加密行（原 67-70 行）：

```java
            // 如果有密码字段且不为空,则进行MD5加密
            if(user.getPassword() != null && !user.getPassword().isEmpty()){
                user.setPassword(MD5(user.getPassword()));
            }
```

改为：

```java
            // 如果有密码字段且不为空,则进行BCrypt加密
            if(user.getPassword() != null && !user.getPassword().isEmpty()){
                user.setPassword(PasswordUtils.encode(user.getPassword()));
            }
```

- [ ] **Step 3: 添加导入**

在 `UserController.java` 导入区（`import com.wms.common.Log;` 附近）加一行：

```java
import com.wms.common.PasswordUtils;
```

- [ ] **Step 4: 编译验证**

Run: `mvn -f wms/pom.xml compile`
Expected: `BUILD SUCCESS`（私有 MD5 暂保留，login 仍引用）

- [ ] **Step 5: Commit**

```bash
git add wms/src/main/java/com/wms/controller/UserController.java
git commit -m "refactor: 新增/更新用户密码改用 BCrypt 加密

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>"
```

---

### Task 5: UserController 登录改造 + 删除私有 MD5

**Files:**
- Modify: `wms/src/main/java/com/wms/controller/UserController.java`（login 方法 85-126 行、jwtLogin 方法 128-180 行、MD5 方法 369-390 行、导入 25-26 行）

- [ ] **Step 1: 重写 login（基于Session）方法**

将整个 `login` 方法（原 85-126 行）替换为：

```java
    //登录（基于Session）
    @Log("用户登录")
    @PostMapping("/login")
    public Result login(@RequestBody User user, HttpSession session){
        // 按账号查询候选用户，再校验密码（BCrypt每次哈希不同，不能等值查询）
        List<User> list = userService.lambdaQuery()
                .eq(User::getNo, user.getNo())
                .list();

        User user1 = null;
        for (User u : list) {
            if (PasswordUtils.verify(user.getPassword(), u.getPassword())) {
                user1 = u;
                break;
            }
        }

        if(user1 != null){
            // 校验账号是否被注销
            if("N".equals(user1.getIsValid())){
                return Result.fail("该账号已被注销，无法登录");
            }

            // 存量MD5/明文密码命中后自动升级为BCrypt
            if(!PasswordUtils.isBcrypt(user1.getPassword())){
                user1.setPassword(PasswordUtils.encode(user.getPassword()));
                userService.updateById(user1);
            }

            // 将用户信息存入session
            session.setAttribute("user", user1);
            session.setAttribute("username", user1.getName());
            session.setAttribute("userId", user1.getId());

            // 根据用户的roleId查询该角色有权访问的菜单列表
            List<Menu> allMenus = menuService.list();
            // 在内存中过滤包含roleId权限的菜单
            List<Menu> filteredMenus = allMenus.stream()
                    .filter(menu -> menu.getMenuRight() != null &&
                            menu.getMenuRight().contains(String.valueOf(user1.getRoleId())))
                    .collect(Collectors.toList());

            // 组装返回数据
            HashMap res = new HashMap();
            res.put("user", user1);
            res.put("menus", filteredMenus);
            return Result.suc(res);
        }
        return Result.fail("账号或密码错误");
    }
```

（语义保持：密码错误/用户不存在 → `账号或密码错误`；密码正确但已注销 → `该账号已被注销，无法登录`，且**不**为已注销账号写升级哈希。）

- [ ] **Step 2: 重写 jwtLogin 方法**

将整个 `jwtLogin` 方法（原 128-180 行）替换为：

```java
    /**
     * 基于JWT的登录接口（支持7天免登录）
     * @param loginDTO 登录请求DTO（包含no, password, rememberMe）
     * @return 登录结果（包含JWT Token和用户信息）
     */
    @Log("用户JWT登录")
    @PostMapping("/jwtLogin")
    public Result jwtLogin(@RequestBody LoginDTO loginDTO){
        // 参数校验
        if(loginDTO.getNo() == null || loginDTO.getPassword() == null){
            return Result.fail("账号和密码不能为空");
        }

        // 按账号查询候选用户，再校验密码（BCrypt每次哈希不同，不能等值查询）
        List<User> list = userService.lambdaQuery()
                .eq(User::getNo, loginDTO.getNo())
                .list();

        User user = null;
        for (User u : list) {
            if (PasswordUtils.verify(loginDTO.getPassword(), u.getPassword())) {
                user = u;
                break;
            }
        }

        if(user != null){
            // 校验账号是否被注销
            if("N".equals(user.getIsValid())){
                return Result.fail("该账号已被注销，无法登录");
            }

            // 存量MD5/明文密码命中后自动升级为BCrypt
            if(!PasswordUtils.isBcrypt(user.getPassword())){
                user.setPassword(PasswordUtils.encode(loginDTO.getPassword()));
                userService.updateById(user);
            }

            // 生成JWT Token（根据rememberMe参数设置过期时间）
            boolean rememberMe = loginDTO.getRememberMe() != null && loginDTO.getRememberMe();
            String token = JwtUtils.generateToken(user.getId(), user.getNo(), user.getRoleId(), rememberMe);

            // 根据用户的roleId查询该角色有权访问的菜单列表
            List<Menu> allMenus = menuService.list();
            List<Menu> filteredMenus = allMenus.stream()
                    .filter(menu -> menu.getMenuRight() != null &&
                            menu.getMenuRight().contains(String.valueOf(user.getRoleId())))
                    .collect(Collectors.toList());

            // 组装返回数据
            HashMap<String, Object> res = new HashMap<>();
            res.put("token", token);
            res.put("user", user);
            res.put("menus", filteredMenus);
            res.put("rememberMe", rememberMe);
            res.put("expireTime", rememberMe ? "7天" : "12小时");

            return Result.suc(res);
        }
        return Result.fail("账号或密码错误");
    }
```

- [ ] **Step 3: 删除私有 MD5 方法与多余导入**

删除文件末尾的私有 `MD5()` 方法（原 369-390 行，含其 javadoc 注释）：

```java
    /**
     * MD5加密方法
     * @param input 待加密的字符串
     * @return 加密后的32位十六进制字符串
     */
    private String MD5(String input) {
        ...
    }
```

删除导入区两行（原 25-26 行）：

```java
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
```

- [ ] **Step 4: 全量编译验证**

Run: `mvn -f wms/pom.xml compile`
Expected: `BUILD SUCCESS`

Run: `grep -rn "MD5" wms/src/main/java/`
Expected: 仅 `wms/src/main/java/com/wms/common/PasswordUtils.java` 中的 `md5`/`MD5_HEX_REGEX`/注释命中，`UserController`、`UserServiceImpl` 无残留

- [ ] **Step 5: Commit**

```bash
git add wms/src/main/java/com/wms/controller/UserController.java
git commit -m "refactor: 登录改用BCrypt校验+存量密码自动升级，删除私有MD5

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>"
```

---

### Task 6: 端到端验证（对照 spec 验收标准）

**Files:** 无代码改动。前置条件：MySQL（localhost:3308/wms02）已启动，库中 user 表有存量数据（如 complete_test_data.sql 的 admin/123456）。

- [ ] **Step 1: 启动后端**

Run（新终端常驻）: `mvn -f wms/pom.xml spring-boot:run`
Expected: 日志出现 `Started WmsApplication ... Tomcat started on port 8090`

- [ ] **Step 2: 存量账号首次登录（触发升级）**

Run: `curl -s -X POST http://localhost:8090/user/login -H "Content-Type: application/json" -d "{\"no\":\"admin\",\"password\":\"123456\"}"`
Expected: `"code":200`，返回体含 `"user"` 与 `"menus"`

- [ ] **Step 3: 验证升级结果（SQL 检查）**

Run: `mysql -u root -p123456 -h 127.0.0.1 -P 3308 wms02 -e "SELECT no, LEFT(password,4) AS prefix, LENGTH(password) AS len FROM user WHERE no='admin';"`
Expected: `prefix` 为 `$2a$` 或 `$2b$`，`len` 为 `60`

（若本机无 mysql 客户端，等价验证：Step 4 的二次登录成功即证明写回的 BCrypt 哈希可被正确校验。）

- [ ] **Step 4: 升级后二次登录（走 BCrypt 校验路径）**

Run: `curl -s -X POST http://localhost:8090/user/login -H "Content-Type: application/json" -d "{\"no\":\"admin\",\"password\":\"123456\"}"`
Expected: `"code":200`（BCrypt 哈希比对通过）

- [ ] **Step 5: 错误密码**

Run: `curl -s -X POST http://localhost:8090/user/login -H "Content-Type: application/json" -d "{\"no\":\"admin\",\"password\":\"wrongpwd\"}"`
Expected: `"code":500`（或非 200），`msg` 为 `账号或密码错误`

- [ ] **Step 6: 全量回归（含既有单测）**

Run: `mvn -f wms/pom.xml test "-Dtest=PasswordUtilsTest,UserServiceImplTest"`
Expected: `Tests run: 11, Failures: 0, Errors: 0` + `BUILD SUCCESS`

注意：不要跑无 `-Dtest` 过滤的 `mvn test`——`WmsApplicationTests` 是 `@SpringBootTest`，会拉起完整上下文，仅在环境齐备时才运行。

---

### Task 7: 更新 CLAUDE.md 变更记录并收尾提交

**Files:**
- Modify: `CLAUDE.md`

- [ ] **Step 1: 补变更记录**

在 `CLAUDE.md` 的 `## 5. 变更记录` 标题之后（`### 2026-12-30 菜单更名` 之前）插入：

```markdown
### 2026-12-30 密码加密 MD5 → BCrypt

#### 一、安全变更
- 新增/修改密码一律 **BCrypt 加盐哈希**（spring-security-crypto，strength=10），替代无盐 MD5
- 登录由"账号+密码等值查询"改为**先查账号、再校验密码**（BCrypt 每次哈希不同）
- **存量密码登录时自动升级**：旧 MD5 / 明文命中后立即重哈希为 BCrypt 写回，用户无感知，无需改库

#### 二、后端变更
- **新增** `wms/src/main/java/com/wms/common/PasswordUtils.java` — encode/verify/isBcrypt；verify 三级兼容（BCrypt→旧MD5→明文），MD5 仅存于该类的存量比对
- `UserController`：/save、/update 改用 `PasswordUtils.encode`；/login、/jwtLogin 改为按账号查询+密码校验+自动升级；移除私有 MD5()
- `UserServiceImpl.updatePassword`：原密码走 `PasswordUtils.verify`，新密码 `encode()`；移除私有 MD5()
- `pom.xml`：新增 `spring-security-crypto` 依赖

#### 三、不改动
- 表结构（`password VARCHAR(100)` 已兼容 BCrypt 60 字符）、前端、`mod`/`saveorMod` 遗留接口
```

- [ ] **Step 2: Commit（连同 spec 与本计划文档）**

```bash
git add CLAUDE.md docs/superpowers/specs/2026-12-30-bcrypt-password-design.md docs/superpowers/plans/2026-12-30-bcrypt-password.md
git commit -m "docs: 密码BCrypt改造变更记录+设计/计划文档

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>"
```

---

## Self-Review 记录

- **Spec 覆盖**：依赖（Task 1）、PasswordUtils（Task 2）、updatePassword（Task 3）、save/update（Task 4）、login/jwtLogin+删MD5（Task 5）、验收标准（Task 6）、变更记录（Task 7）——spec 第 1-6 节全部有对应任务，无缺口。
- **占位符扫描**：无 TBD/TODO/略；所有代码步骤含完整代码。
- **类型一致性**：`PasswordUtils.encode(String)->String`、`verify(String,String)->boolean`、`isBcrypt(String)->boolean` 在 Task 2 定义与 Task 3/4/5 调用一致；`UserServiceImpl.updatePassword(Integer,String,String)->boolean` 签名与 `UserService` 接口一致。
