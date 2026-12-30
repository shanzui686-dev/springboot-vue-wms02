-- ============================================
-- 菜单名称调整：用户账号管理 → 收银员账号管理
-- 执行时间: 2026-12-30
-- ============================================
UPDATE menu SET menuName = '收银员账号管理' WHERE menuCode = 'user' AND menuName = '用户账号管理';

-- 验证更新结果
SELECT menuCode, menuName FROM menu WHERE menuCode = 'user';
