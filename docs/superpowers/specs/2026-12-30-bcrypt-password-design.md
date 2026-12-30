# 密码加密改造：MD5 → BCrypt 设计文档

- 日期：2026-12-30
- 状态：已确认（用户批准）
- 选型：spring-security-crypto（`BCryptPasswordEncoder`）
- 迁移策略：登录时自动升级（存量 MD5/明文密码无感知迁移，无需改库）

## 1. 背景与目标

当前密码使用 MD5 裸哈希（无盐），存储在 `user.password` 列。MD5 可彩虹表破解，且哈希确定性导致同密码同哈希。目标：

- 新存储的密码一律使用 BCrypt（加盐、慢哈希、防彩虹表）
- 存量 MD5 密码（含测试数据明文）登录时**自动升级**为 BCrypt，用户无感知
- 登录接口不再依赖"密码等值查询"

## 2. 现状

| 位置 | 用途 | 现行为 |
|------|------|--------|
| `UserController.MD5()` | 新增/更新/登录/改密 | 私有 MD5 方法 |
| `UserController./login`、`/jwtLogin` | 登录 | `MD5(输入) `后按 `no + password` 等值查询 |
| `UserController./save`、`/update` | 新增/更新用户 | 密码非空时 MD5 入库 |
| `UserServiceImpl.updatePassword` | 修改密码 | 原密码 MD5 比对，新密码 MD5 入库 |
| `user.password` 列 | 存储 | `VARCHAR(100)`（可容纳 BCrypt 60 字符，**无需 ALTER**） |

前端登录/改密均传明文，本次不改动前端。

## 3. 设计决策

1. **BCrypt 库**：`org.springframework.security:spring-security-crypto`（版本由 Spring Boot 3.2 父 POM 管理，不写死）
2. **存量密码三级兼容 + 自动升级**（`PasswordUtils.verify`）：
   - `stored` 以 `$2` 开头 → BCrypt 校验（`BCryptPasswordEncoder.matches`）
   - 32 位十六进制 → MD5 比对（旧哈希）
   - 其余 → 明文直接比对（`complete_test_data.sql` 测试数据遗留）
   - 命中且非 BCrypt 格式 → 调用方用 `encode()` 重写入库，完成升级
3. **登录查询方式**：先按 `no` 查用户，再校验密码（BCrypt 每次哈希不同，无法等值查询）
4. **错误文案**：用户不存在/密码错误统一返回 `账号或密码错误`，不区分原因

## 4. 详细设计

### 4.1 新增 `wms/src/main/java/com/wms/common/PasswordUtils.java`

静态工具类，统一密码出入口（替代两处私有 MD5）：

```java
public static String encode(String raw)       // BCrypt strength=10 加盐哈希
public static boolean verify(String raw, String stored)  // 三级兼容校验
public static boolean isBcrypt(String stored) // stored 是否已是 BCrypt 哈希（$2 开头）
// 私有 md5(String)：仅供旧数据校验比对，注释标明"仅兼容存量，新密码禁用"
```

### 4.2 `UserController` 改造

- `/save`、`/update`：密码非空时改 `PasswordUtils.encode()`（语义与现状一致：空密码不覆盖）
- `/login`、`/jwtLogin`：
  1. 按 `no` 查用户（保留原列表取值方式）；
  2. `PasswordUtils.verify(输入, user.getPassword())` 校验；
  3. 匹配且 `!isBcrypt(stored)` → `encode(输入)` 写回该用户（自动升级）；
  4. 校验通过后沿用原流程（注销校验 / session / JWT / 菜单过滤）
- 删除私有 `MD5()` 及 `java.security.MessageDigest` 导入

### 4.3 `UserServiceImpl.updatePassword`

- 原密码 `PasswordUtils.verify()` 比对（旧 MD5 用户可正常改密），失败抛 `原密码错误`
- 新密码 `PasswordUtils.encode()` 入库（无需对旧哈希升级——直接被替换）
- 删除私有 `MD5()`

### 4.4 错误处理

- 用户不存在 / 密码错误 → `账号或密码错误`（登录）、`原密码错误`（改密）
- BCrypt 校验内部异常 → `密码校验异常`，不泄露细节

## 5. 不改动的部分

- 表结构（`password VARCHAR(100)` 已兼容）
- 前端（登录/改密传明文现状不变）
- `UserController.mod` / `saveorMod` 遗留接口（前端未用其传密码，避免扩大范围）
- 测试数据 `complete_test_data.sql`（明文由三级兼容兜底，首个登录即升级）

## 6. 验收标准

1. 新增用户 / 修改密码后，数据库 `password` 为 BCrypt 哈希（`$2` 开头 60 字符）
2. 存量 MD5 账号正常登录，登录后 `password` 自动变为 BCrypt 哈希
3. 明文测试账号（如 admin/123456）正常登录并自动升级
4. 错误密码登录返回 `账号或密码错误`，改密时原密码错误返回 `原密码错误`
5. 项目编译通过，`MD5` 仅存在于 `PasswordUtils` 的兼容比对中
